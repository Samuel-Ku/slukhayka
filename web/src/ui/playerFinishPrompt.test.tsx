// @vitest-environment jsdom
/**
 * W4.1 — «Запит після завершення книги відкриває ту саму форму»: the
 * player sheet, on a completed book, offers the SAME ListenerReviewFormSheet
 * the book page uses (the AC's single entry — no second form, no second
 * button shape anywhere). Without Firebase stores the prompt is absent.
 */
import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AudioEngine } from "../player/audioEngine";
import {
  LocalListeningStateStore,
  type StorageLike,
} from "../player/localState";
import { setUiLocale } from "../i18n/locale";
import { InMemoryReviewsStore } from "../reviews/store";
import { PlayerSheet } from "./PlayerSheet";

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

function engineWithCompletedBook(): {
  engine: AudioEngine;
  store: LocalListeningStateStore;
} {
  const store = new LocalListeningStateStore(new MapStorage());
  const engine = new AudioEngine({ relayBase: "/api", store });
  // Drive the inner PlaybackEngine to the last chapter's end — the same
  // parking state the T5 binding publishes on the media element's ended.
  engine.engine.load(
    [
      {
        title: "Глава 1",
        streamUrl: "https://4read.org/uploads/audio/1.mp3",
        durationSeconds: 60,
      },
    ],
    { startChapter: 0, startPositionSeconds: 59.9 }
  );
  engine.engine.play();
  engine.engine.observePosition(60);
  engine.engine.markCompleted();
  return { engine, store };
}

beforeEach(() => {
  setUiLocale("uk");
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

describe("the player finish prompt (W4.1)", () => {
  it("opens an existing review for editing and retains its creation time", async () => {
    const { engine } = engineWithCompletedBook();
    const store = new InMemoryReviewsStore();
    const workId = "книга|автор";
    store.seed({ workId, uid: "u", authorName: "Слухач", rating: 4, body: "Текст", createdAt: 123 });
    render(<PlayerSheet engine={engine} onClose={vi.fn()}
      lastPlayed={{ title: "Книга", author: "Автор", url: "https://a/book" }}
      profile={{ uid: "u", nickname: "Слухач" }} reviewsStore={store} bookmarksStore={null} />);
    await userEvent.click(await screen.findByRole("button", { name: "Написати відгук" }));
    expect(await screen.findByDisplayValue("Текст")).toBeTruthy();
    await userEvent.click(screen.getByRole("button", { name: "Зберегти" }));
    await waitFor(async () => expect(await store.getForWork(workId)).toMatchObject([
      { body: "Текст", rating: 4, createdAt: 123, editedAt: expect.any(Number) },
    ]));
  });

  it("offers the same review form after the book completes", async () => {
    const { engine } = engineWithCompletedBook();
    const reviewsStore = new InMemoryReviewsStore();
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={{
          title: "Неостанній бій",
          author: "Костянтин Шелест",
          narrator: "Олександр Волох",
          language: "uk",
          url: "https://4read.org/7611-neostannij-bij.html",
        }}
        profile={{ uid: "uid-1", nickname: "Слухач-0001" }}
        reviewsStore={reviewsStore}
        bookmarksStore={null}
      />
    );
    await waitFor(() =>
      expect(
        screen.getByRole("button", { name: "Написати відгук" })
      ).toBeTruthy()
    );
    await userEvent.click(
      screen.getByRole("button", { name: "Написати відгук" })
    );
    // The SAME form sheet: heading «Ваш відгук», stars, body, publish.
    // #1688 — the player overlay is a dialog itself, so target the REVIEW
    // sheet by its own accessible name instead of the first dialog.
    const form = within(screen.getByRole("dialog", { name: /Відгук про/ }));
    expect(form.getByRole("heading", { name: "Ваш відгук" })).toBeTruthy();
    await userEvent.click(form.getByRole("radio", { name: "4 із 5" }));
    await userEvent.type(
      form.getByLabelText("Текст відгуку (необов’язково)"),
      "Дочитав — сподобалось!"
    );
    await userEvent.click(form.getByRole("button", { name: "Опублікувати" }));
    await waitFor(async () => {
      const reviews = await reviewsStore.getForWork(
        "неостанній бій|костянтин шелест"
      );
      expect(reviews).toHaveLength(1);
      expect(reviews[0]).toMatchObject({
        uid: "uid-1",
        rating: 4,
        body: "Дочитав — сподобалось!",
      });
    });
  });

  it("Escape inside the review form closes only the form, not the player (#1697)", async () => {
    const { engine } = engineWithCompletedBook();
    const reviewsStore = new InMemoryReviewsStore();
    const onClose = vi.fn();
    render(
      <PlayerSheet
        engine={engine}
        onClose={onClose}
        lastPlayed={{
          title: "Неостанній бій",
          author: "Костянтин Шелест",
          narrator: "Олександр Волох",
          language: "uk",
          url: "https://4read.org/7611-neostannij-bij.html",
        }}
        profile={{ uid: "uid-1", nickname: "Слухач-0001" }}
        reviewsStore={reviewsStore}
        bookmarksStore={null}
      />
    );
    // The form closes; the player dialog stays.
    await userEvent.click(
      await screen.findByRole("button", { name: "Написати відгук" })
    );
    expect(screen.getAllByRole("dialog")).toHaveLength(2);
    // A real browser dispatches keydown with the FOCUSED element as target (the
    // form's heading): the player's nested-dialog guard must then stay silent.
    const target = document.activeElement;
    expect(target).not.toBe(document.body);
    fireEvent.keyDown(target ?? document.body, { key: "Escape" });
    await waitFor(() =>
      expect(screen.queryByRole("dialog", { name: /Відгук про/ })).toBeNull()
    );
    expect(screen.getAllByRole("dialog")).toHaveLength(1);
    expect(onClose).not.toHaveBeenCalled();
  });

  it("prints the position and the seek value with hours on a long book", async () => {
    const store = new LocalListeningStateStore(new MapStorage());
    const engine = new AudioEngine({ relayBase: "/api", store });
    await engine.loadBook(
      {
        title: "Довга книга",
        chapters: [
          {
            title: "Глава 1",
            streamUrl: "https://4read.org/uploads/audio/1.mp3",
            durationSeconds: 46800,
          },
        ],
        editionId: "ed-long",
        workId: "Довга книга|Автор",
      },
      0,
      { forceChapter: true, startPositionSeconds: 7507 }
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
    expect(screen.getByText("Позиція: 2:05:07")).toBeTruthy();
    const slider = screen.getByRole("slider", {
      name: "Позиція відтворення",
    });
    expect(slider.getAttribute("aria-valuetext")).toBe(
      "2:05:07 / 13:00:00"
    );
    expect(screen.queryByText("125:07 / 780:00")).toBeNull();
    engine.dispose();
  });

  it("shows no prompt without the reviews store (honest no-Firebase state)", () => {
    const { engine } = engineWithCompletedBook();
    render(
      <PlayerSheet
        engine={engine}
        onClose={vi.fn()}
        lastPlayed={{
          title: "Неостанній бій",
          author: "Костянтин Шелест",
          narrator: "Олександр Волох",
          language: "uk",
          url: "https://4read.org/7611-neostannij-bij.html",
        }}
        profile={null}
        reviewsStore={null}
        bookmarksStore={null}
      />
    );
    expect(
      screen.queryByRole("button", { name: "Написати відгук" })
    ).toBeNull();
  });
});
