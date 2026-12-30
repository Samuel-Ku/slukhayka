// @vitest-environment jsdom
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
} from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { IDBFactory } from "fake-indexeddb";
import { api } from "../api/client";
import type { BookDetail, UnifiedSource } from "../worker/types";
import { CatalogCardRow } from "./Catalog";
import * as availability from "./catalogAvailability";

const a: UnifiedSource = { sourceId: "sound-books", url: "https://s/A" };
const b: UnifiedSource = { sourceId: "sluhayua", url: "https://s/B" };
const latest = { ...a, url: "https://s/latest/A" };
const detail = (url: string): BookDetail => ({
  url,
  title: "Книга",
  author: "Автор",
  genres: [],
  otherNarrations: [],
  relatedBooks: [],
  chapters: [{ title: "1", streamUrl: url + "/audio" }],
});
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}
const readCached = availability.readAvailabilityAssertion;
async function expectVerdict(
  source: UnifiedSource,
  verdict: availability.AvailabilityVerdict,
  message: RegExp
) {
  const writes = vi.mocked(availability.writeAvailabilityAssertion);
  expect(writes).toHaveBeenCalledOnce();
  await writes.mock.results[0].value;
  expect(await readCached("edition", source.sourceId)).toMatchObject({
    verdict,
  });
  expect(screen.getByText(message)).toBeTruthy();
}
beforeEach(() => {
  localStorage.setItem("slukhayka.ui_language", "uk");
  vi.spyOn(availability, "readAvailabilityAssertion").mockResolvedValue(null);
  vi.stubGlobal("indexedDB", new IDBFactory());
  vi.spyOn(availability, "writeAvailabilityAssertion");
  vi.spyOn(availability, "probeStreamPlaying").mockResolvedValue(true);
  vi.spyOn(api, "book").mockImplementation(async (_, url) => detail(url));
});
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  localStorage.clear();
});

async function start(
  sources = [a],
  play = vi.fn(async (_: BookDetail) => true)
) {
  const open = vi.fn();
  const row = (items: UnifiedSource[]) => (
    <CatalogCardRow
      card={detail(items[0]?.url ?? a.url)}
      onSave={vi.fn()}
      editionId="edition"
      sources={items}
      onPlay={play}
      onOpenBook={open}
    />
  );
  const view = render(row(sources));
  const update = (items: UnifiedSource[]) => view.rerender(row(items));
  const click = async () =>
    act(async () => {
      fireEvent.click(screen.getByRole("button", { name: "Слухати: Книга" }));
    });
  await click();
  return { update, open, play, click };
}

it.each(["book", "probe", "failure", "same URL, different source"])(
  "withdraws a removed pair during %s",
  async (stage) => {
    const book = deferred<BookDetail | null>(),
      probe = deferred<boolean>();
    if (stage === "probe")
      vi.mocked(availability.probeStreamPlaying).mockReturnValueOnce(
        probe.promise
      );
    else vi.mocked(api.book).mockReturnValueOnce(book.promise);
    const { update, open, play } = await start();
    const replacement =
      stage === "same URL, different source" ? { ...b, url: a.url } : latest;
    update([replacement]);
    const signal =
      stage === "probe"
        ? vi.mocked(availability.probeStreamPlaying).mock.calls[0][1]
        : vi.mocked(api.book).mock.calls[0][2];
    await act(async () => {
      book.resolve(stage === "failure" ? null : detail(a.url));
      probe.resolve(true);
    });
    fireEvent.click(
      screen.getByRole("button", { name: "Відкрити книгу: Книга" })
    );
    expect(open).toHaveBeenCalledWith(replacement.url, replacement.sourceId);
    expect(play).not.toHaveBeenCalled();
    expect(signal?.aborted).toBe(true);
    expect(availability.writeAvailabilityAssertion).not.toHaveBeenCalled();
    expect(screen.getByRole("button", { name: "Слухати: Книга" })).toBeTruthy();
    if (stage !== "probe")
      expect(availability.probeStreamPlaying).not.toHaveBeenCalled();
  }
);

it("keeps a valid contender through reordering, additions and withdrawal of its rival", async () => {
  const first = deferred<BookDetail>(),
    second = deferred<BookDetail>();
  vi.mocked(api.book)
    .mockReturnValueOnce(first.promise)
    .mockReturnValueOnce(second.promise);
  const { update, play } = await start([a, b]);
  update([{ ...b }, { ...a }, latest]);
  update([latest, { ...b }]);
  await act(async () => first.resolve(detail(a.url)));
  expect(play).not.toHaveBeenCalled();
  await act(async () => second.resolve(detail(b.url)));
  expect(play).toHaveBeenCalledWith(detail(b.url), 0);
  expect(api.book).toHaveBeenCalledTimes(2);
});

it("ignores an already settled failure when its pair leaves the race", async () => {
  const second = deferred<BookDetail | null>();
  vi.mocked(api.book)
    .mockResolvedValueOnce({ ...detail(a.url), chapters: [] })
    .mockReturnValueOnce(second.promise);
  const { update } = await start([a, b]);
  update([b]);
  await act(async () => second.resolve(null));
  await expectVerdict(b, "temporary-failure", failed);
  expect(await readCached("edition", a.sourceId)).toBeNull();
});

it("an old onPlay failure and finally cannot publish or detach a second click", async () => {
  const started = deferred<boolean>(),
    next = deferred<BookDetail>();
  const play = vi
    .fn(async (_: BookDetail) => true)
    .mockReturnValueOnce(started.promise);
  const { update, click } = await start([a], play);
  expect(play).toHaveBeenCalledOnce();
  update([latest]);
  vi.mocked(api.book).mockReturnValueOnce(next.promise);
  await click();
  await act(async () => started.resolve(false));
  expect(availability.writeAvailabilityAssertion).not.toHaveBeenCalled();
  update([b, { ...latest }]);
  await act(async () => next.resolve(detail(latest.url)));
  expect(play).toHaveBeenCalledTimes(2);
  expect(play).toHaveBeenLastCalledWith(detail(latest.url), 0);
  expect(availability.writeAvailabilityAssertion).toHaveBeenCalledOnce();
  expect(availability.writeAvailabilityAssertion).toHaveBeenCalledWith(
    expect.objectContaining({ sourceId: latest.sourceId, verdict: "playing" })
  );
});

it("keeps a pending click when equivalent pairs move or a source joins", async () => {
  const pending = deferred<BookDetail>();
  vi.mocked(api.book).mockReturnValueOnce(pending.promise);
  const { update, play } = await start();
  update([{ ...a }]);
  update([b, { ...a }]);
  await act(async () => pending.resolve(detail(a.url)));
  expect(play).toHaveBeenCalledWith(detail(a.url), 0);
  expect(api.book).toHaveBeenCalledOnce();
});

it("keeps details scoped to the winning pair when URLs coincide", async () => {
  const probe = deferred<boolean>();
  vi.mocked(api.book).mockImplementation(async (source, url) => ({
    ...detail(url),
    title: source,
  }));
  vi.mocked(availability.probeStreamPlaying)
    .mockReturnValueOnce(probe.promise)
    .mockResolvedValueOnce(false);
  const { play } = await start([a, { ...b, url: a.url }]);
  await act(async () => probe.resolve(true));
  expect(play).toHaveBeenCalledWith(
    expect.objectContaining({ title: a.sourceId }),
    0
  );
});

const gated: UnifiedSource = {
  sourceId: "ukrainianaudiobooks",
  url: "https://ukrainianaudiobooks.com/book",
};
const session = /потребує сесії/;
const missing = /Джерело не віддає аудіо/;
const failed = /Джерело тимчасово не відповідає/;
const offline = /Немає мережі/;

it("links the session verdict to the registered HTTPS home and drops it on replacement", async () => {
  const { update } = await start([gated]);
  const href = screen
    .getByText("Відкрити Ukrainian Audiobooks")
    .closest("a")
    ?.getAttribute("href");
  update([a]);
  expect(screen.queryByText(session)).toBeNull();
  expect(screen.queryByRole("link")).toBeNull();
  expect(href).toBe("https://ukrainianaudiobooks.com/");
});

it("uses the registered home for a session fallback, never the card URL", async () => {
  vi.mocked(api.book).mockResolvedValue(null);
  const { update } = await start([
    a,
    { ...gated, url: "https://elsewhere.invalid/" },
  ]);
  update([{ ...gated, url: "https://elsewhere.invalid/" }, a]);
  expect(screen.getByRole<HTMLAnchorElement>("link").href).toBe(
    "https://ukrainianaudiobooks.com/"
  );
});

it.each(["replace URL", "empty and return", "add source"])(
  "expires completed errors on source set change: %s",
  async (mode) => {
    vi.mocked(api.book).mockResolvedValue({ ...detail(a.url), chapters: [] });
    const { update } = await start();
    expect(screen.getByText(missing)).toBeTruthy();
    update([{ ...a }]);
    expect(screen.getByText(missing)).toBeTruthy();
    if (mode === "empty and return") update([]);
    update(
      mode === "replace URL" ? [latest] : mode === "add source" ? [a, b] : [a]
    );
    expect(screen.queryByText(missing)).toBeNull();
  }
);

it("clears offline and temporary verdicts but keeps the saved Edition", async () => {
  vi.spyOn(navigator, "onLine", "get").mockReturnValue(false);
  const { update, click } = await start();
  expect(screen.getByText(offline)).toBeTruthy();
  fireEvent.click(screen.getByRole("button", { name: /Зберегти:/ }));
  update([latest]);
  expect(screen.queryByText(offline)).toBeNull();
  vi.spyOn(navigator, "onLine", "get").mockReturnValue(true);
  vi.mocked(api.book).mockResolvedValue(null);
  await click();
  expect(screen.getByText(failed)).toBeTruthy();
  update([b]);
  expect(screen.queryByText(failed)).toBeNull();
  expect(screen.getByRole("button", { pressed: true })).toBeTruthy();
});

it("expires a preflight verdict and ignores a late preflight after replacement", async () => {
  let intersect!: () => void;
  vi.stubGlobal(
    "IntersectionObserver",
    class {
      constructor(fn: (items: { isIntersecting: boolean }[]) => void) {
        intersect = () => fn([{ isIntersecting: true }]);
      }
      observe() {}
      disconnect() {}
    }
  );
  const pending = deferred<BookDetail | null>();
  vi.mocked(api.book).mockReturnValueOnce(pending.promise);
  const row = (s: UnifiedSource[]) => (
    <CatalogCardRow
      editionId="edition"
      card={detail(a.url)}
      sources={s}
      onOpenBook={vi.fn()}
      onPlay={vi.fn()}
    />
  );
  const view = render(row([gated]));
  await act(async () => intersect());
  expect(screen.getByText(session)).toBeTruthy();
  view.rerender(row([gated, b]));
  await act(async () => intersect());
  expect(screen.queryByText(session)).toBeNull();
  view.rerender(row([a]));
  await act(async () => intersect());
  view.rerender(row([latest]));
  vi.mocked(availability.writeAvailabilityAssertion).mockClear();
  await act(async () => pending.resolve(null));
  expect(screen.queryByText(failed)).toBeNull();
  expect(availability.writeAvailabilityAssertion).not.toHaveBeenCalled();
});

it("publishes the retained failure on expansion and clears it on a successful retry", async () => {
  const pending = deferred<BookDetail | null>();
  vi.mocked(api.book).mockReturnValueOnce(pending.promise);
  const { update, click, play } = await start();
  update([b, a]);
  await act(async () => pending.resolve(null));
  await expectVerdict(a, "temporary-failure", failed);
  update([a, b]);
  expect(screen.getByText(failed)).toBeTruthy();
  vi.mocked(availability.writeAvailabilityAssertion).mockClear();
  await click();
  expect(play).toHaveBeenCalledOnce();
  expect(screen.queryByText(failed)).toBeNull();
  const writes = vi.mocked(availability.writeAvailabilityAssertion);
  await writes.mock.results[0].value;
  expect(await readCached("edition", a.sourceId)).toMatchObject({
    verdict: "playing",
  });
});

it("shows the retained browser candidate after the other source leaves", async () => {
  const pending = deferred<BookDetail | null>();
  vi.mocked(api.book).mockReturnValueOnce(pending.promise);
  const { update } = await start([gated, a]);
  await act(async () => update([gated]));
  await expectVerdict(gated, "session-required", session);
  expect(screen.getByRole<HTMLAnchorElement>("link").href).toBe(
    "https://ukrainianaudiobooks.com/"
  );
  update([a, gated]);
  expect(screen.queryByText(session)).toBeNull();
  await act(async () => pending.resolve(null));
  expect(availability.writeAvailabilityAssertion).toHaveBeenCalledOnce();
});

it.each(["retained", "removed then restored"])(
  "publishes onPlay refusal only for an uninterrupted winner: %s",
  async (mode) => {
    const started = deferred<boolean>();
    const play = vi.fn(async (_: BookDetail) => started.promise);
    const { update } = await start([a], play);
    expect(play).toHaveBeenCalledOnce();
    if (mode === "removed then restored") update([latest]);
    update([b, a]);
    await act(async () => started.resolve(false));
    if (mode === "retained")
      await expectVerdict(a, "temporary-failure", failed);
    else {
      expect(screen.queryByText(failed)).toBeNull();
      expect(availability.writeAvailabilityAssertion).not.toHaveBeenCalled();
      expect(await readCached("edition", a.sourceId)).toBeNull();
    }
  }
);

it.each(["audio-missing", "no-network"] as const)(
  "publishes %s for the surviving pair",
  async (verdict) => {
    const pending = deferred<BookDetail | null>();
    vi.mocked(api.book).mockReturnValueOnce(pending.promise);
    const { update } = await start();
    update([a, b]);
    if (verdict === "no-network")
      vi.spyOn(navigator, "onLine", "get").mockReturnValue(false);
    await act(async () =>
      pending.resolve(
        verdict === "no-network" ? null : { ...detail(a.url), chapters: [] }
      )
    );
    await expectVerdict(
      a,
      verdict,
      verdict === "no-network" ? offline : missing
    );
  }
);
