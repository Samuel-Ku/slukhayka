// @vitest-environment jsdom
/**
 * W5.1 (ticket 12) — the player's three panes, pinned:
 * - the chapter list shows every chapter with the current position and
 *   jumps on click (Android's chapter sheet);
 * - the sleep timer renders Android's exact option set, counts down on the
 *   transport clock, and extends by +15;
 * - the bookmarks pane adds/jumps/deletes with Android's exact-scope
 *   confirmation and the honest empty state.
 */
import "fake-indexeddb/auto";
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AudioEngine, AUTO_BOOKMARK_NOTE } from "../player/audioEngine";
import {
  LocalListeningStateStore,
  type StorageLike,
} from "../player/localState";
import { PlayerBookmarksStore } from "../player/bookmarks";
import { openListenerDatabase } from "../local/idb";
import {
  LISTENER_DB_VERSION,
  LISTENER_STORES,
  PLAYER_BOOKMARKS_STORE,
} from "../local/schema";
import { setUiLocale } from "../i18n/locale";
import {
  BookmarksPane,
  ChapterList,
  SleepTimerPane,
  formatClock,
  type BookmarkContext,
} from "./playerExtras";
import { PlayerSheet } from "./PlayerSheet";
import { InMemoryReviewsStore } from "../reviews/store";
import { OfflineAudioPrimer } from "../offline/primer";
import { relayUrlFor } from "../player/audioEngine";

class MapStorage implements StorageLike {
  private map = new Map<string, string>();
  getItem(key: string): string | null {
    return this.map.get(key) ?? null;
  }

  setItem(key: string, value: string): void {
    this.map.set(key, value);
  }

  removeItem(key: string): void {
    this.map.delete(key);
  }
}

function freshBookmarksStore(): PlayerBookmarksStore {
  return new PlayerBookmarksStore(() =>
    openListenerDatabase(LISTENER_DB_VERSION, LISTENER_STORES)
  );
}

function freshEngine(): AudioEngine {
  return new AudioEngine({
    relayBase: "/api",
    store: new LocalListeningStateStore(new MapStorage()),
  });
}

const CHAPTERS = [
  {
    title: "Глава 1",
    streamUrl: "https://4read.org/uploads/audio/1.mp3",
    durationSeconds: 600,
  },
  {
    title: "Глава 2",
    streamUrl: "https://4read.org/uploads/audio/2.mp3",
    durationSeconds: 300,
  },
];

const CONTEXT: BookmarkContext = {
  workId: "Книга|Автор",
  editionId: "ed-1",
  bookTitle: "Книга",
  chapterIndex: 1,
  chapterTitle: "Глава 2",
  positionSeconds: 42,
};

beforeEach(async () => {
  setUiLocale("uk");
  // fake-indexeddb is a shared singleton per test file — start clean.
  const db = await openListenerDatabase(LISTENER_DB_VERSION, LISTENER_STORES);
  await db?.clear(PLAYER_BOOKMARKS_STORE);
  db?.close();
});

afterEach(() => {
  cleanup();
  // The locale store is module-level; reset it so a later test file in the
  // same worker never inherits the English strings from this suite.
  setUiLocale("uk");
  vi.restoreAllMocks();
  vi.useRealTimers();
  Object.defineProperty(navigator, "onLine", {
    configurable: true,
    value: true,
  });
});

/** A tiny in-memory cache for the offline primer (mirrors primer.test.ts). */
class FakeCache {
  private entries = new Map<string, Response>();
  async match(request: RequestInfo | string): Promise<Response | undefined> {
    return this.entries.get(String(request));
  }

  async put(request: RequestInfo | string, response: Response): Promise<void> {
    this.entries.set(String(request), response);
  }

  async keys(): Promise<readonly string[]> {
    return Array.from(this.entries.keys());
  }

  async delete(request: RequestInfo | string): Promise<boolean> {
    return this.entries.delete(String(request));
  }
}

async function primedEngine(streamUrls: string[]): Promise<AudioEngine> {
  const cache = new FakeCache();
  const primer = new OfflineAudioPrimer({
    fetchImpl: vi.fn(),
    cacheStorage: {
      open: vi.fn(async () => cache as unknown as Cache),
    } as unknown as CacheStorage,
    isOnline: () => true,
  });
  const engine = new AudioEngine({
    relayBase: "/api",
    store: new LocalListeningStateStore(new MapStorage()),
    offlinePrimer: primer,
  });
  // Seed the cache exactly like the real primer would after listening.
  await Promise.all(
    streamUrls.map((url) =>
      cache.put(
        relayUrlFor("/api", url),
        new Response("audio-bytes", { status: 200 })
      )
    )
  );
  return engine;
}

describe("formatClock", () => {
  // The Android reference rule (MainViewModel.formatTime): hours appear only
  // when there are hours; below one hour the minutes are still two digits.
  it.each([
    [0, "00:00"],
    [42, "00:42"],
    [3599, "59:59"],
    [3600, "1:00:00"],
    [7507, "2:05:07"],
    [46800, "13:00:00"],
  ])("formats %i seconds as %s", (seconds, expected) => {
    expect(formatClock(seconds)).toBe(expected);
  });

  it("normalises dirty values to an honest 00:00", () => {
    expect(formatClock(Number.NaN)).toBe("00:00");
    expect(formatClock(-5)).toBe("00:00");
    expect(formatClock(Number.POSITIVE_INFINITY)).toBe("00:00");
  });
});

describe("ChapterList", () => {
  it("renders every chapter, marks the current one with the position", () => {
    render(
      <ChapterList
        chapters={CHAPTERS}
        currentIndex={1}
        currentPosition={42}
        onJump={vi.fn()}
      />
    );
    expect(screen.getByRole("button", { name: /Глава 1/ })).toBeTruthy();
    const current = screen.getByRole("button", { name: /^Глава 2/ });
    expect(current).toBeTruthy();
    expect(current.getAttribute("aria-current")).toBe("true");
    expect(screen.getByText("00:42")).toBeTruthy();
    expect(screen.getByText("10:00")).toBeTruthy();
  });

  it("updates the clock, active row, cache and jump handler without losing focus", () => {
    const props = {
      chapters: CHAPTERS,
      currentIndex: 0,
      currentPosition: 59,
      onJump: vi.fn(),
    };
    const { rerender } = render(<ChapterList {...props} />);
    const first = screen.getByRole("button", { name: /Глава 1.*00:59/ });
    first.focus();
    rerender(<ChapterList {...props} currentPosition={60} />);
    expect(first.getAttribute("aria-label")).toContain("01:00");
    expect(first.textContent).toContain("01:00");

    const next = { ...props, currentIndex: 1, currentPosition: 0 };
    rerender(<ChapterList {...next} />);
    expect(document.activeElement).toBe(first);
    expect(first.hasAttribute("aria-current")).toBe(false);
    expect(first.getAttribute("aria-label")).toBe("Глава 1");
    expect(screen.getByRole("button", { name: /Глава 2.*00:00/ }).getAttribute("aria-current")).toBe("true");

    const cachedUrls = new Set([CHAPTERS[0].streamUrl]);
    rerender(<ChapterList {...next} cachedUrls={cachedUrls} />);
    expect(first.textContent).toContain("у кеші");
    const onJump = vi.fn();
    rerender(<ChapterList {...next} cachedUrls={cachedUrls} onJump={onJump} />);
    fireEvent.click(first);
    expect(onJump).toHaveBeenCalledWith(0);
    expect(props.onJump).not.toHaveBeenCalled();
  });

  it("shows hours for a 13-hour chapter and a long current position", () => {
    render(
      <ChapterList
        chapters={[
          {
            title: "Глава 1",
            streamUrl: "https://4read.org/uploads/audio/1.mp3",
            durationSeconds: 46800,
          },
        ]}
        currentIndex={0}
        currentPosition={7507}
        onJump={vi.fn()}
      />
    );
    expect(screen.getByText("13:00:00")).toBeTruthy();
    expect(screen.getByText("2:05:07")).toBeTruthy();
    expect(screen.queryByText("780:00")).toBeNull();
    expect(screen.queryByText("125:07")).toBeNull();
  });

  it("reports the unknown duration honestly instead of fabricating one", () => {
    render(
      <ChapterList
        chapters={[{ title: "Глава 1", streamUrl: "https://x/1.mp3" }]}
        currentIndex={0}
        currentPosition={0}
        onJump={vi.fn()}
      />
    );
    expect(screen.getByText("Тривалість невідома")).toBeTruthy();
  });

  it("jumps on click with the clicked chapter index", () => {
    const onJump = vi.fn();
    render(
      <ChapterList
        chapters={CHAPTERS}
        currentIndex={0}
        currentPosition={0}
        onJump={onJump}
      />
    );
    fireEvent.click(screen.getByRole("button", { name: /^Глава 2/ }));
    expect(onJump).toHaveBeenCalledWith(1);
  });
});

describe("SleepTimerPane", () => {
  it("renders Android`s option set verbatim", () => {
    render(<SleepTimerPane engine={freshEngine()} />);
    expect(screen.getByText("Вимкнено")).toBeTruthy();
    expect(screen.getByText("До кінця розділу")).toBeTruthy();
    for (const minutes of [5, 15, 30, 45, 60, 90]) {
      expect(screen.getByText(`${minutes} хвилин`)).toBeTruthy();
    }
  });

  it("arms a countdown, shows the remainder on the transport clock, and extends +15", async () => {
    vi.useFakeTimers();
    const engine = freshEngine();
    await engine.loadBook(
      { title: "Книга", chapters: CHAPTERS, editionId: "e1", workId: "w1" },
      0,
      { forceChapter: true }
    );
    engine.pause(); // stop the play ticker; the timer's own clock keeps running
    render(<SleepTimerPane engine={engine} />);
    fireEvent.click(screen.getByText("15 хвилин"));
    expect(screen.getByText("Залишилось: 15:00")).toBeTruthy();
    act(() => vi.advanceTimersByTime(60_000));
    expect(screen.getByText("Залишилось: 14:00")).toBeTruthy();
    fireEvent.click(screen.getByText("Додати 15 хвилин до таймера"));
    expect(screen.getByText("Залишилось: 29:00")).toBeTruthy();
  });

  it("the end-of-chapter option counts down to the actual chapter boundary", async () => {
    vi.useFakeTimers();
    const engine = freshEngine();
    const media = Object.assign(new EventTarget(), {
      src: "",
      currentTime: 0,
      duration: 600,
      playbackRate: 1,
      volume: 1,
      ended: false,
      paused: true,
      play(): Promise<void> {
        this.paused = false;
        return Promise.resolve();
      },
      pause(): void {
        this.paused = true;
      },
      load(): void {
        this.currentTime = 0;
        this.ended = false;
      },
      removeAttribute(name: string): void {
        if (name === "src") this.src = "";
      },
    });
    engine.attachAudio(media as unknown as HTMLAudioElement);
    await engine.loadBook(
      { title: "Книга", chapters: CHAPTERS, editionId: "e1", workId: "w1" },
      0,
      { forceChapter: true }
    );
    media.dispatchEvent(new Event("playing"));
    engine.seek(90);
    render(<SleepTimerPane engine={engine} />);
    fireEvent.click(screen.getByText("До кінця розділу"));
    expect(screen.getByText("До кінця розділу: 8:30")).toBeTruthy();
    act(() => {
      media.currentTime = 300;
      media.dispatchEvent(new Event("timeupdate"));
      vi.advanceTimersByTime(1_000);
    });
    expect(screen.getByText("До кінця розділу: 5:00")).toBeTruthy();
    act(() => {
      media.currentTime = 600;
      media.ended = true;
      media.paused = true;
      media.dispatchEvent(new Event("ended"));
    });
    // Natural media end fires the timer: no countdown or extend action.
    expect(screen.queryByText(/Залишилось/)).toBeNull();
    expect(screen.queryByText("Додати 15 хвилин до таймера")).toBeNull();
    expect(engine.getState()).toMatchObject({
      status: "paused",
      chapterIndex: 0,
      positionSeconds: 600,
    });
    engine.dispose();
  });

  it("extending a countdown preserves the exact remainder (Android`s +15 rule)", async () => {
    vi.useFakeTimers();
    const engine = freshEngine();
    await engine.loadBook(
      { title: "Книга", chapters: CHAPTERS, editionId: "e1", workId: "w1" },
      0,
      { forceChapter: true }
    );
    engine.pause();
    render(<SleepTimerPane engine={engine} />);
    fireEvent.click(screen.getByText("5 хвилин"));
    act(() => vi.advanceTimersByTime(18_000));
    fireEvent.click(screen.getByText("Додати 15 хвилин до таймера"));
    // 4:42 + 15:00 = 19:42 — the exact remainder was preserved.
    expect(screen.getByText("Залишилось: 19:42")).toBeTruthy();
  });
});

describe("BookmarksPane", () => {
  it("shows the honest empty state before any bookmark", async () => {
    render(
      <BookmarksPane
        store={freshBookmarksStore()}
        context={CONTEXT}
        onJump={vi.fn()}
      />
    );
    await waitFor(() =>
      expect(screen.getByText("Для цієї книги ще немає закладок.")).toBeTruthy()
    );
  });

  it("adds a bookmark with a note and lists it", async () => {
    const user = userEvent.setup();
    const store = freshBookmarksStore();
    render(<BookmarksPane store={store} context={CONTEXT} onJump={vi.fn()} />);
    await user.click(await screen.findByText("Додати закладку"));
    await user.type(
      screen.getByLabelText("Нотатка або важлива цитата (необов’язково)"),
      "Цитата з розділу"
    );
    await user.click(screen.getByText("Зберегти закладку"));
    await waitFor(() => expect(screen.getByText("00:42")).toBeTruthy());
    expect(screen.getByText("Глава 2")).toBeTruthy();
    expect(screen.getByText("Цитата з розділу")).toBeTruthy();
    expect(await store.forWork("Книга|Автор")).toHaveLength(1);
  });

  it("defaults the note to «Закладка на {time}» when empty", async () => {
    const user = userEvent.setup();
    render(
      <BookmarksPane
        store={freshBookmarksStore()}
        context={CONTEXT}
        onJump={vi.fn()}
      />
    );
    await user.click(await screen.findByText("Додати закладку"));
    await user.click(screen.getByText("Зберегти закладку"));
    await waitFor(() =>
      expect(screen.getByText("Закладка на 00:42")).toBeTruthy()
    );
  });

  it("offers jumps only for the current edition and refreshes the count on change", async () => {
    const store = freshBookmarksStore();
    for (const editionId of ["ed-1", "ed-2"]) {
      await store.add({ workId: CONTEXT.workId, editionId, chapterIndex: 1, chapterTitle: editionId, timestampSeconds: 30, note: "" });
    }
    const count = vi.fn();
    const props = { store, onJump: vi.fn(), onCountChange: count };
    const { rerender } = render(<BookmarksPane {...props} context={CONTEXT} />);
    await screen.findByText("ed-1");
    expect(screen.queryByText("ed-2")).toBeNull();
    expect(count).toHaveBeenLastCalledWith(1);
    rerender(<BookmarksPane {...props} context={{ ...CONTEXT, editionId: "ed-2" }} />);
    await screen.findByText("ed-2");
    expect(screen.queryByText("ed-1")).toBeNull();
  });

  it("jumps to the bookmark with its exact chapter and position", async () => {
    const user = userEvent.setup();
    const store = freshBookmarksStore();
    const bookmark = await store.add({
      workId: "Книга|Автор",
      editionId: "ed-1",
      chapterIndex: 3,
      chapterTitle: "Глава 4",
      timestampSeconds: 130,
      note: "",
    });
    const onJump = vi.fn();
    render(<BookmarksPane store={store} context={CONTEXT} onJump={onJump} />);
    const row = await screen.findByText("02:10");
    const jump = row.closest("li")!.querySelector("button")!;
    await user.click(jump);
    expect(onJump).toHaveBeenCalledWith(
      expect.objectContaining({
        id: bookmark!.id,
        chapterIndex: 3,
        timestampSeconds: 130,
      })
    );
  });

  it("shows a long bookmark's time with hours", async () => {
    const store = freshBookmarksStore();
    await store.add({
      workId: "Книга|Автор",
      editionId: "ed-1",
      chapterIndex: 0,
      chapterTitle: "Глава 1",
      timestampSeconds: 7507,
      note: "",
    });
    render(<BookmarksPane store={store} context={CONTEXT} onJump={vi.fn()} />);
    expect(await screen.findByText("2:05:07")).toBeTruthy();
    expect(screen.queryByText("125:07")).toBeNull();
  });

  it("deletes with the exact-scope confirmation (question + consequence)", async () => {
    const user = userEvent.setup();
    const store = freshBookmarksStore();
    await store.add({
      workId: "Книга|Автор",
      editionId: "ed-1",
      chapterIndex: 1,
      chapterTitle: "Глава 2",
      timestampSeconds: 42,
      note: "Цитата",
    });
    render(<BookmarksPane store={store} context={CONTEXT} onJump={vi.fn()} />);
    const row = await screen.findByText("00:42");
    const buttons = row.closest("li")!.querySelectorAll("button");
    await user.click(buttons[1]);
    // Android's exact-scope wording: the question names book, chapter, time.
    const dialog = within(await screen.findByRole("alertdialog"));
    expect(
      dialog.getByText("Видалити закладку у «Книга», розділ «Глава 2», 00:42?")
    ).toBeTruthy();
    expect(
      dialog.getByText(
        "Нотатку «Цитата» буде видалено без можливості відновлення."
      )
    ).toBeTruthy();
    await user.click(dialog.getByText("Видалити"));
    await waitFor(() =>
      expect(screen.getByText("Для цієї книги ще немає закладок.")).toBeTruthy()
    );
    expect(await store.forWork("Книга|Автор")).toHaveLength(0);
  });
});

describe("the sleep timer transport (Android`s onFinish semantics)", () => {
  it("a fired timer pauses playback and writes the auto-bookmark", async () => {
    // shouldAdvanceTime: fake-indexeddb schedules via setImmediate, which a
    // frozen clock would starve — the real event loop keeps draining it.
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const store = freshBookmarksStore();
    const engine = new AudioEngine({
      relayBase: "/api",
      store: new LocalListeningStateStore(new MapStorage()),
      bookmarks: store,
    });
    await engine.loadBook(
      {
        title: "Книга",
        chapters: CHAPTERS,
        editionId: "e1",
        workId: "Книга|Автор",
      },
      0,
      { forceChapter: true }
    );
    engine.setSleepTimer(5);
    act(() => vi.advanceTimersByTime(300_000));
    // Android's onFinish: pause + the «Авто-закладка (Таймер сну)» row.
    expect(engine.getState().status).toBe("paused");
    const list = await store.forWork("Книга|Автор");
    expect(list).toHaveLength(1);
    expect(list[0]).toMatchObject({
      note: AUTO_BOOKMARK_NOTE,
      workId: "Книга|Автор",
      editionId: "e1",
      chapterIndex: 0,
    });
  });

  it("an end-of-chapter timer re-arms at the next chapter boundary", async () => {
    vi.useFakeTimers();
    const engine = freshEngine();
    await engine.loadBook(
      { title: "Книга", chapters: CHAPTERS, editionId: "e1", workId: "w1" },
      0,
      { forceChapter: true }
    );
    engine.pause();
    engine.seek(590); // 10 s left in chapter 0 (600 s)
    engine.setSleepTimer(-1);
    expect(engine.getSleepTimerState()).toMatchObject({
      isEndOfChapter: true,
      remainingSeconds: 10,
    });
    engine.jumpTo(1, 0); // chapter change — the timer re-arms at the new boundary
    expect(engine.getSleepTimerState()).toMatchObject({
      isEndOfChapter: true,
      remainingSeconds: 300,
    });
  });
});

describe("PlayerSheet panes (W5.1)", () => {
  it("hosts the three tabs and reports the honest bookmark count", async () => {
    const user = userEvent.setup();
    const engine = freshEngine();
    await engine.loadBook(
      {
        title: "Книга",
        chapters: CHAPTERS,
        editionId: "ed-1",
        workId: "Книга|Автор",
      },
      1,
      { forceChapter: true, startPositionSeconds: 42 }
    );
    engine.pause(); // stop the transport ticker for the test
    const store = freshBookmarksStore();
    await store.add({
      workId: "Книга|Автор",
      editionId: "ed-1",
      chapterIndex: 0,
      chapterTitle: "Глава 1",
      timestampSeconds: 10,
      note: "",
    });
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={{
          title: "Книга",
          author: "Автор",
          url: "https://4read.org/1.html",
        }}
        profile={null}
        reviewsStore={new InMemoryReviewsStore()}
        bookmarksStore={store}
      />
    );
    expect(screen.getByRole("tab", { name: "Розділи (2)" })).toBeTruthy();
    await waitFor(() =>
      expect(screen.getByRole("tab", { name: "Закладки (1)" })).toBeTruthy()
    );
    // Chapters tab: current chapter marked with its position.
    expect(screen.getByRole("button", { name: /^Глава 2/ })).toBeTruthy();
    // Bookmarks tab: the seeded bookmark appears and jumps via the engine.
    await user.click(screen.getByRole("tab", { name: /Закладки/ }));
    await waitFor(() => expect(screen.getByText("00:10")).toBeTruthy());
    const jump = vi.spyOn(engine, "jumpTo");
    const row = screen.getByText("00:10").closest("li")!;
    await user.click(row.querySelector("button")!);
    expect(jump).toHaveBeenCalledWith(0, 10);
    // The sleep timer tab offers Android's options.
    await user.click(screen.getByRole("tab", { name: "Таймер сну" }));
    expect(screen.getByText("До кінця розділу")).toBeTruthy();
  });

  it("seeks across the real chapter duration, not a 100-second literal", async () => {
    // #1686 — the range input used `max={100}` while positions are absolute
    // seconds, so a 10-minute chapter could only ever seek to 1:40.
    const engine = freshEngine();
    await engine.loadBook(
      {
        title: "Книга",
        chapters: CHAPTERS,
        editionId: "ed-1",
        workId: "Книга|Автор",
      },
      0,
      { forceChapter: true, startPositionSeconds: 300 }
    );
    engine.pause();
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
      />
    );
    const slider = screen.getByRole("slider", {
      name: "Позиція відтворення",
    }) as HTMLInputElement;
    expect(slider.max).toBe("600");
    // 5:00 of a 10-minute chapter: the thumb sits in the middle, not at the end.
    expect(slider.value).toBe("300");
    expect(slider.getAttribute("aria-valuetext")).toBe("05:00 / 10:00");
    fireEvent.change(slider, { target: { value: "420" } });
    expect(engine.getState().positionSeconds).toBe(420);
    engine.dispose();
  });

  it("hides the seek range instead of guessing when the duration is unknown", async () => {
    // ADR-0014/0059: an unknown duration is not a range. A literal max would
    // lie about where the listener can seek; the honest state is no slider.
    const engine = freshEngine();
    await engine.loadBook(
      {
        title: "Книга",
        chapters: [
          {
            title: "Глава 1",
            streamUrl: "https://4read.org/uploads/audio/1.mp3",
          },
        ],
        editionId: "ed-1",
        workId: "Книга|Автор",
      },
      0,
      { forceChapter: true }
    );
    engine.pause();
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
      />
    );
    expect(
      screen.queryByRole("slider", { name: "Позиція відтворення" })
    ).toBeNull();
    engine.dispose();
  });

  it("draws the same player as a right-hand pane when the window has room", async () => {
    const engine = freshEngine();
    await engine.loadBook(
      {
        title: "Книга",
        chapters: CHAPTERS,
        editionId: "ed-1",
        workId: "Книга|Автор",
      },
      0,
      { forceChapter: true }
    );
    engine.pause();
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
        placement="pane"
      />
    );
    const sheet = document.querySelector(".player-sheet-pane") as HTMLElement;
    expect(sheet).toBeTruthy();
    // A pane is in the layout, not over it: no fixed overlay for a window
    // that has already given the player its own column (#1236/#1205).
    expect(sheet.style.position).toBe("static");
    expect(screen.getByRole("button", { name: /Закрити/ })).toBeTruthy();
  });

  it("marks cached chapters «у кеші» from the real cache and shows the offline state honestly", async () => {
    const engine = await primedEngine([CHAPTERS[0].streamUrl]);
    await engine.loadBook(
      {
        title: "Книга",
        chapters: CHAPTERS,
        editionId: "ed-1",
        workId: "Книга|Автор",
      },
      0,
      { forceChapter: true }
    );
    engine.pause();
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
      />
    );
    // Online: no offline chip; only the truly cached chapter carries the badge.
    await waitFor(() => expect(screen.getByText("у кеші")).toBeTruthy());
    const rows = screen.getAllByRole("button", { name: /^Глава/ });
    expect(rows[0]!.textContent).toContain("у кеші");
    expect(rows[1]!.textContent).not.toContain("у кеші");
    expect(screen.queryByText("Офлайн — грає з кешу")).toBeNull();

    // The network drops: the chip names the honest source of truth — the
    // current (cached) chapter plays from the cache.
    Object.defineProperty(navigator, "onLine", {
      configurable: true,
      value: false,
    });
    window.dispatchEvent(new Event("offline"));
    await waitFor(() =>
      expect(screen.getByText("Офлайн — грає з кешу")).toBeTruthy()
    );
  });

  it("shows the plain offline state when the current chapter is not cached", async () => {
    const engine = await primedEngine([CHAPTERS[0].streamUrl]);
    await engine.loadBook(
      {
        title: "Книга",
        chapters: CHAPTERS,
        editionId: "ed-1",
        workId: "Книга|Автор",
      },
      1,
      { forceChapter: true }
    );
    engine.pause();
    Object.defineProperty(navigator, "onLine", {
      configurable: true,
      value: false,
    });
    window.dispatchEvent(new Event("offline"));
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
      />
    );
    // The current chapter (Глава 2) is NOT cached — only «Офлайн», never
    // a fabricated «грає з кешу».
    await waitFor(() => expect(screen.getByText("Офлайн")).toBeTruthy());
    expect(screen.queryByText("Офлайн — грає з кешу")).toBeNull();
  });

  it("offers the exact 0.05 speed step beside the presets (1.1 / 1.15)", async () => {
    const engine = freshEngine();
    await engine.loadBook(
      {
        title: "Книга",
        chapters: CHAPTERS,
        editionId: "ed-1",
        workId: "Книга|Автор",
      },
      0,
      { forceChapter: true }
    );
    engine.pause();
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
      />
    );

    const exact = screen.getByLabelText("Точна швидкість");
    fireEvent.change(exact, { target: { value: "1.1" } });
    expect(engine.getState().speed).toBe(1.1);
    fireEvent.change(exact, { target: { value: "1.15" } });
    expect(engine.getState().speed).toBe(1.15);
    expect((screen.getByRole("combobox") as HTMLSelectElement).value).toBe(
      "1.15"
    );
  });

  it("shows the honest empty bookmarks state without a loaded book", () => {
    render(
      <PlayerSheet
        engine={freshEngine()}
        onClose={vi.fn()}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={freshBookmarksStore()}
      />
    );
    fireEvent.click(screen.getByRole("tab", { name: /Закладки/ }));
    expect(screen.getByText("Для цієї книги ще немає закладок.")).toBeTruthy();
  });
});

describe("player overlay is a modal dialog (#1688)", () => {
  async function loadPlayer(engine: AudioEngine): Promise<void> {
    await engine.loadBook(
      {
        title: "Книга",
        chapters: CHAPTERS,
        editionId: "ed-1",
        workId: "Книга|Автор",
      },
      0,
      { forceChapter: true }
    );
    engine.pause();
  }

  it("is a labelled modal, moves focus inside and traps Tab", async () => {
    const engine = freshEngine();
    await loadPlayer(engine);
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
      />
    );

    const dialog = screen.getByRole("dialog");
    expect(dialog.getAttribute("aria-modal")).toBe("true");
    expect(dialog.getAttribute("aria-labelledby")).toBe("player-sheet-heading");
    // Focus starts INSIDE the player, not on the page underneath.
    expect(dialog.contains(document.activeElement)).toBe(true);

    const focusable = Array.from(
      dialog.querySelectorAll<HTMLElement>(
        'button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])'
      )
    );
    const first = focusable[0];
    const last = focusable[focusable.length - 1];
    last.focus();
    fireEvent.keyDown(document, { key: "Tab" });
    // Tab from the last control wraps to the first — it never escapes.
    expect(document.activeElement).toBe(first);
  });

  it("Escape closes and returns focus to the opener", async () => {
    const engine = freshEngine();
    await loadPlayer(engine);
    const trigger = document.createElement("button");
    trigger.textContent = "opener";
    document.body.appendChild(trigger);
    trigger.focus();
    const onClose = vi.fn();
    const { unmount } = render(
      <PlayerSheet
        engine={engine}
        onClose={onClose}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
      />
    );
    expect(screen.getByRole("dialog").contains(document.activeElement)).toBe(
      true
    );

    fireEvent.keyDown(document, { key: "Escape" });
    await waitFor(() => expect(onClose).toHaveBeenCalled());
    unmount();
    expect(document.activeElement).toBe(trigger);
    trigger.remove();
  });

  it("an Escape inside a NESTED dialog does not close the player", async () => {
    const engine = freshEngine();
    await loadPlayer(engine);
    const onClose = vi.fn();
    render(
      <PlayerSheet
        engine={engine}
        onClose={onClose}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
      />
    );
    // The review form (and future sheets) render their own role="dialog"
    // inside the player; their Escape must not discard the player + draft.
    const nested = document.createElement("div");
    nested.setAttribute("role", "dialog");
    nested.setAttribute("aria-label", "review");
    const nestedButton = document.createElement("button");
    nestedButton.textContent = "nested";
    nested.appendChild(nestedButton);
    document.body.appendChild(nested);
    nestedButton.focus();
    try {
      fireEvent.keyDown(nestedButton, { key: "Escape" });
      expect(onClose).not.toHaveBeenCalled();
    } finally {
      // A failing expectation must not leak the role="dialog" node into the
      // next test (it made the pane/no-dialog assertion flaky).
      nested.remove();
    }
  });

  it("the wide pane stays a plain non-modal column", async () => {
    const engine = freshEngine();
    await loadPlayer(engine);
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
        placement="pane"
      />
    );
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("names play/pause in both UI locales", async () => {
    const engine = freshEngine();
    await engine.loadBook(
      {
        title: "Книга",
        chapters: CHAPTERS,
        editionId: "ed-1",
        workId: "Книга|Автор",
      },
      0,
      { forceChapter: true }
    );
    engine.pause();
    const props = {
      engine,
      onClose: vi.fn(),
      lastPlayed: {
        title: "Книга",
        author: "Автор",
        narrator: "Диктор",
        url: "https://4read.org/1.html",
      },
      profile: null,
      reviewsStore: null,
      bookmarksStore: null,
    } as const;
    setUiLocale("uk");
    const view = render(<PlayerSheet {...props} />);
    expect(screen.getByRole("button", { name: /^Грати/ })).toBeTruthy();
    view.unmount();
    setUiLocale("en");
    render(<PlayerSheet {...props} />);
    expect(screen.getByRole("button", { name: /^Play/ })).toBeTruthy();
  });

  it("uses the pause name while the engine is playing", async () => {
    const engine = freshEngine();
    await engine.loadBook(
      {
        title: "Книга",
        chapters: CHAPTERS,
        editionId: "ed-1",
        workId: "Книга|Автор",
      },
      0,
      { forceChapter: true }
    );
    vi.spyOn(engine, "getState").mockReturnValue({
      ...engine.getState(),
      status: "playing",
    });
    setUiLocale("uk");
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
      />
    );
    expect(screen.getByRole("button", { name: /^Пауза/ })).toBeTruthy();
  });

  it("falls back to the chapter-only heading when no book is loaded", async () => {
    const engine = freshEngine();
    await loadPlayer(engine);
    engine.pause();
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={null}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
      />
    );
    const heading = screen.getByRole("heading", { name: "Розділ 1" });
    expect(document.activeElement).toBe(heading);
  });
});
