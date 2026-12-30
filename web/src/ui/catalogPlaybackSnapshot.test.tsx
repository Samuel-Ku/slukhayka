// @vitest-environment jsdom
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
} from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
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
beforeEach(() => {
  localStorage.setItem("slukhayka.ui_language", "uk");
  vi.spyOn(availability, "readAvailabilityAssertion").mockResolvedValue(null);
  vi.spyOn(availability, "writeAvailabilityAssertion").mockResolvedValue();
  vi.spyOn(availability, "probeStreamPlaying").mockResolvedValue(true);
  vi.spyOn(api, "book").mockImplementation(async (_, url) => detail(url));
});
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  localStorage.clear();
});

async function start(
  sources = [a],
  play = vi.fn(async (_: BookDetail) => true)
) {
  const open = vi.fn();
  const row = (items: UnifiedSource[]) => (
    <CatalogCardRow
      card={detail(items[0].url)}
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
  expect(availability.writeAvailabilityAssertion).toHaveBeenCalledWith(
    expect.objectContaining({
      sourceId: b.sourceId,
      verdict: "temporary-failure",
    })
  );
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
