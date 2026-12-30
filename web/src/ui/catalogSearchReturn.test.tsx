// @vitest-environment jsdom
/**
 * W3.4 — the global search round-trip (spec-22 T3 pattern): 🔍 expands,
 * ✕/Escape clears+collapses, the results header carries an honest count,
 * and — the AC's core — returning from a book preserves the query AND the
 * scroll place (Android keeps the screen on the backstack; the web's
 * Catalog remounts, so the tab remembers both).
 */
import { act, cleanup, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import "fake-indexeddb/auto";
import { IDBFactory } from "fake-indexeddb";
import { api } from "../api/client";
import { setUiLocale } from "../i18n/locale";
import type { SearchProgress } from "../api/searchStream";
import * as availability from "./catalogAvailability";
import { Catalog } from "./Catalog";
import { resetSearchMemory, searchMemory } from "./searchMemory";
import type { UnifiedWorkPage } from "../worker/types";

const page: UnifiedWorkPage = {
  works: [
    {
      id: "w-more",
      mergeKey: "старий і море|ернест гемінґвей",
      title: "Старий і море",
      author: "Ернест Гемінґвей",
      editions: [
        {
          id: "e1",
          sources: [{ sourceId: "sound-books", url: "https://s/old-man" }],
        },
      ],
    },
    {
      id: "w-short",
      mergeKey: "гайдамаки|тарас шевченко",
      title: "Гайдамаки",
      author: "Тарас Шевченко",
      editions: [
        {
          id: "e2",
          sources: [
            { sourceId: "fourread", url: "https://4read.org/haidamaky" },
          ],
        },
      ],
    },
  ],
};

beforeEach(() => {
  globalThis.indexedDB = new IDBFactory();
  setUiLocale("uk");
  resetSearchMemory();
  vi.spyOn(api, "workFeed").mockResolvedValue(page);
  vi.spyOn(api, "workSearch").mockResolvedValue(page);
  vi.spyOn(api, "catalog").mockResolvedValue({ sections: [] });
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  window.localStorage.clear();
});

async function search(
  user: ReturnType<typeof userEvent.setup>,
  query: string
): Promise<void> {
  await user.click(screen.getByRole("button", { name: "Пошук" }));
  await user.type(screen.getByRole("searchbox"), query);
  await waitFor(() =>
    expect(
      screen.getByRole("heading", { level: 2, name: /Усі джерела· 2$/ })
    ).toBeTruthy()
  );
}

describe("W3.4 global search", () => {
  async function narrationSearch(initial = "BC") {
    const user = userEvent.setup();
    const open = vi.fn(),
      save = vi.fn(),
      play = vi.fn(async () => true);
    let send!: SearchProgress;
    let finish!: (page: UnifiedWorkPage) => void;
    vi.mocked(api.workSearch).mockImplementationOnce(
      (_q, _s, _signal, progress) => {
        send = progress!;
        return new Promise((resolve) => {
          finish = resolve;
        });
      }
    );
    render(<Catalog onOpenBook={open} onSaveWork={save} onPlay={play} />);
    await user.click(screen.getByRole("button", { name: "Пошук" }));
    await user.type(screen.getByRole("searchbox"), "мор");
    await waitFor(() => expect(send).toBeDefined());
    const update = (
      ids: string,
      workId = "first",
      final = false,
      prefix = ""
    ) => {
      const result: UnifiedWorkPage = {
        works: [
          {
            ...page.works[0],
            id: workId,
            editions: [...ids].map((id) => ({
              id,
              narrator: id,
              sources: [
                { sourceId: "sound-books", url: "https://s/" + prefix + id },
              ],
            })),
          },
        ],
      };
      act(() => (final ? finish(result) : send(result, ["librivox"])));
    };
    update(initial);
    const select = () =>
      screen.getByRole<HTMLSelectElement>("combobox", {
        name: /Обрати начитку/,
      });
    const chooseC = () =>
      user.selectOptions(select(), screen.getByRole("option", { name: "C" }));
    const selected = () => select().selectedOptions[0].textContent;
    return { user, open, save, play, update, chooseC, selected };
  }

  function mockPlayback() {
    vi.spyOn(availability, "probeStreamPlaying").mockResolvedValue(true);
    vi.spyOn(api, "book").mockImplementation(async (_source, url) => ({
      url,
      title: "Море",
      author: "Автор",
      genres: [],
      otherNarrations: [],
      relatedBooks: [],
      chapters: [{ title: "1", streamUrl: "https://s/audio" }],
    }));
  }
  it.each(["removed edition", "replaced source"])(
    "uses only the current snapshot while availability is pending: %s",
    async (change) => {
      const { user, open, save, play, update } = await narrationSearch(
        change === "removed edition" ? "CB" : "AB"
      );
      let releaseOld!: () => void, releaseNew!: () => void;
      const oldRead = new Promise<void>((resolve) => {
        releaseOld = resolve;
      });
      const newRead = new Promise<void>((resolve) => {
        releaseNew = resolve;
      });
      const read = vi.spyOn(availability, "readAvailabilityAssertion");
      // Prime both rankings, then keep two newer reads in flight.
      read.mockResolvedValue(null);
      await act(async () => {
        update(change === "removed edition" ? "CB" : "AB");
      });
      read.mockImplementation(async () => {
        await oldRead;
        return null;
      });
      update(change === "removed edition" ? "CB" : "AB");
      read.mockImplementation(async (editionId, sourceId) => {
        await newRead;
        return editionId === "B"
          ? { editionId, sourceId, verdict: "playing", observedAt: Date.now() }
          : null;
      });
      update("AB", "first", false, "latest/");
      mockPlayback();
      async function check(id: string) {
        const url = "https://s/latest/" + id;
        await user.click(
          screen.getByRole("button", { name: /Зберегти: Старий/ })
        );
        expect(save).toHaveBeenLastCalledWith(
          expect.objectContaining({
            editions: [
              expect.objectContaining({ id: "A" }),
              expect.objectContaining({ id: "B" }),
            ],
          }),
          expect.objectContaining({
            id,
            sources: [expect.objectContaining({ url })],
          })
        );
        await user.click(
          screen.getByRole("button", { name: /Відкрити книгу: Старий/ })
        );
        expect(open).toHaveBeenLastCalledWith(url, "sound-books");
        await user.click(
          screen.getByRole("button", { name: /Слухати: Старий/ })
        );
        await waitFor(() =>
          expect(play).toHaveBeenLastCalledWith(
            expect.objectContaining({ url }),
            0
          )
        );
      }
      await check("A");
      await act(async () => releaseNew());
      await act(async () => releaseOld());
      await check("B");
    }
  );

  it("opens, saves and plays C after a late A moves it from second to third", async () => {
    const { user, open, save, play, update, chooseC, selected } =
      await narrationSearch();
    await chooseC();
    update("ABC", "first", true);
    await screen.findByRole("option", { name: "A" });
    await user.click(
      screen.getByRole("button", { name: /Відкрити книгу: Старий/ })
    );
    expect(open.mock.calls[0][0]).toBe("https://s/C");
    expect(selected()).toBe("C");
    await user.click(screen.getByRole("button", { name: /Зберегти: Старий/ }));
    expect(save.mock.calls[0][1]).toMatchObject({
      id: "C",
      sources: [{ url: "https://s/C" }],
    });
    mockPlayback();
    await user.click(screen.getByRole("button", { name: /Слухати: Старий/ }));
    await waitFor(() =>
      expect(play).toHaveBeenCalledWith(
        expect.objectContaining({ url: "https://s/C" }),
        0
      )
    );
  });

  it("ranks automatically until chosen, and releases a missing Edition or a different Work", async () => {
    const { update, chooseC, selected } = await narrationSearch();
    expect(selected()).toBe("B");
    await availability.writeAvailabilityAssertion({
      editionId: "C",
      sourceId: "sound-books",
      verdict: "playing",
      observedAt: Date.now(),
    });
    update("BC");
    await waitFor(() => expect(selected()).toBe("C"));
    await availability.writeAvailabilityAssertion({
      editionId: "C",
      sourceId: "sound-books",
      verdict: "playing",
      observedAt: 0,
    });
    update("BC");
    await waitFor(() => expect(selected()).toBe("B"));
    await chooseC();
    update("AB");
    await waitFor(() => expect(selected()).toBe("A"));
    update("ABC");
    await screen.findByRole("option", { name: "C" });
    expect(selected()).toBe("A");
    await chooseC();
    update("BC", "other", true);
    await waitFor(() => expect(selected()).toBe("B"));
  });

  it("keeps loading beside early Works and never calls an incomplete empty page a miss", async () => {
    let finish!: (result: UnifiedWorkPage) => void;
    vi.mocked(api.workSearch)
      .mockImplementationOnce((_query, _source, _signal, progress) => {
        progress!(page, ["librivox"]);
        return new Promise((resolve) => {
          finish = resolve;
        });
      })
      .mockResolvedValueOnce({ works: [], failedSources: ["librivox"] });
    const user = userEvent.setup();
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />);
    await search(user, "мор");
    expect(screen.getByText("Шукаємо…")).toBeTruthy();
    expect(screen.queryByText("Нічого не знайшли.")).toBeNull();
    finish(page);
    await waitFor(() => expect(screen.queryByText("Шукаємо…")).toBeNull());
    await user.type(screen.getByRole("searchbox"), "е");
    expect(
      await screen.findByText("Джерело не відповіло — спробуйте пізніше.")
    ).toBeTruthy();
    expect(screen.queryByText("Нічого не знайшли.")).toBeNull();
  });

  it("a complete search shows no partial-result warning", async () => {
    const user = userEvent.setup();
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />);
    await search(user, "мор");

    expect(
      screen.queryByText(
        "Частина джерел не відповіла. Показано доступні результати."
      )
    ).toBeNull();
  });

  it("a partial search names the failed Sources instead of presenting it as complete", async () => {
    vi.mocked(api.workSearch).mockResolvedValue({
      ...page,
      failedSources: ["sluhayua"],
    });
    const user = userEvent.setup();
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />);
    await search(user, "мор");

    // Results of the healthy Sources stay on screen…
    expect(
      screen.getByRole("button", { name: "Відкрити книгу: Старий і море" })
    ).toBeTruthy();
    // …together with the honest notice (#1508).
    expect(
      screen.getByText(
        "Частина джерел не відповіла. Показано доступні результати."
      )
    ).toBeTruthy();
  });

  it("a failed search offers an explicit retry that really repeats the query", async () => {
    // #1581 — the failure used to be a dead end: «Оновити» is hidden in search
    // mode and repeating the same query was a no-op. The retry must start a
    // new explicit generation.
    vi.mocked(api.workSearch)
      .mockResolvedValueOnce(null)
      .mockResolvedValueOnce(page);
    const user = userEvent.setup();
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />);

    await user.click(screen.getByRole("button", { name: "Пошук" }));
    await user.type(screen.getByRole("searchbox"), "мор");
    await screen.findByText("Джерело не відповіло — спробуйте пізніше.");

    await user.click(screen.getByRole("button", { name: "Спробувати ще раз" }));

    await waitFor(() =>
      expect(
        screen.getByRole("button", { name: "Відкрити книгу: Старий і море" })
      ).toBeTruthy()
    );
    expect(vi.mocked(api.workSearch)).toHaveBeenCalledTimes(2);
  });

  it("✕ clears the query and collapses the field", async () => {
    const user = userEvent.setup();
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />);
    await search(user, "мор");
    expect(
      screen.getByRole("button", { name: "Відкрити книгу: Старий і море" })
    ).toBeTruthy();

    await user.click(screen.getByRole("button", { name: "Закрити пошук" }));
    expect(screen.queryByRole("searchbox")).toBeNull();
    // The regular feed is back.
    await waitFor(() =>
      expect(
        screen.getByRole("heading", { level: 2, name: /Усі джерела· 2$/ })
      ).toBeTruthy()
    );
    // The cleared state is remembered too — a later round-trip lands clean.
    expect(searchMemory.query).toBe("");
  });

  it("Escape clears the query and collapses the field", async () => {
    const user = userEvent.setup();
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />);
    await search(user, "мор");
    await user.keyboard("{Escape}");
    expect(screen.queryByRole("searchbox")).toBeNull();
  });

  it("a book round-trip preserves the query and refetches the results", async () => {
    const user = userEvent.setup();
    const { unmount } = render(
      <Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />
    );
    await search(user, "мор");
    expect(
      screen.getByRole("button", { name: "Відкрити книгу: Старий і море" })
    ).toBeTruthy();

    // The book opens: the whole tab unmounts (App replaces it with BookPage).
    unmount();
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />);

    // Back on the tab: the field is expanded with the query and the results
    // came back (the search refetched through the worker).
    const field = await screen.findByRole("searchbox");
    expect((field as HTMLInputElement).value).toBe("мор");
    await waitFor(() =>
      expect(
        screen.getByRole("button", { name: "Відкрити книгу: Старий і море" })
      ).toBeTruthy()
    );
  });

  it("the scroll place is restored once the content settles", async () => {
    const user = userEvent.setup();
    const scrollTo = vi
      .spyOn(window, "scrollTo")
      .mockImplementation(() => undefined);
    Object.defineProperty(window, "scrollY", {
      value: 321,
      configurable: true,
      writable: true,
    });

    const { unmount } = render(
      <Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />
    );
    await search(user, "мор");
    // The unmount records the place (a book opening at 321px).
    unmount();
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />);

    await waitFor(() =>
      expect(
        screen.getByRole("button", { name: "Відкрити книгу: Старий і море" })
      ).toBeTruthy()
    );
    expect(scrollTo).toHaveBeenCalledWith(0, 321);
    // Exactly once: the memory is consumed.
    expect(scrollTo).toHaveBeenCalledTimes(1);
  });

  it("the results header carries an honest count", async () => {
    const user = userEvent.setup();
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />);
    await search(user, "мор");
    // NB: the accessible name flattens the count span («Усі джерела· 2»).
    expect(
      screen.getByRole("heading", { level: 2, name: /Усі джерела· 2$/ })
    ).toBeTruthy();
  });
});
