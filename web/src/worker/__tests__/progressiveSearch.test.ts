import { afterEach, expect, it, vi } from "vitest";
import { api } from "../../api/client";
import { createCatalogSession } from "../../ui/catalogSession";
import worker from "../index";
import sluhay from "../fixtures/sluhayua-search.json?raw";
import knigi from "../fixtures/knigionline-search.html?raw";
import archive from "../fixtures/librivox-archive-search.json";
import { readSearchStream } from "../../api/searchStream";
import {
  workSearchResponse,
  type WorkSearchSourceResult,
} from "../workSearchOutcome";
import type { SourceId, UnifiedWorkPage } from "../types";

afterEach(() => {
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

function network(delay: number) {
  vi.useFakeTimers();
  const requests: string[] = [];
  const hosts: string[] = [];
  const signals: AbortSignal[] = [];
  vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
    if (url.startsWith("/api/work-feed"))
      return Response.json({ ok: true, data: { works: [] } });
    if (url.startsWith("/api/")) {
      requests.push(url);
      signals.push(init.signal!);
      return worker.fetch(new Request("https://test" + url, init), {});
    }
    const host = new URL(url).hostname;
    hosts.push(host);
    if (host === "archive.org") {
      await new Promise((resolve) => setTimeout(resolve, delay));
      const data = structuredClone(archive);
      Object.assign(data.response.docs[0], {
        title: "Єретик",
        creator: "Тарас Шевченко",
      });
      return Response.json(data);
    }
    return new Response(host === "sluhay.com.ua" ? sluhay : knigi);
  });
  return { requests, hosts, signals };
}

it("publishes before LibriVox, then exactly matches JSON including its late duplicate", async () => {
  const { requests, hosts } = network(6000);
  const session = createCatalogSession();
  session.setIntent({ query: "Єретик", source: "all" });
  await vi.advanceTimersByTimeAsync(450);
  expect(session.getState().search).toMatchObject({
    phase: "pending",
    failedSources: [],
  });
  expect(session.getState().visibleSearch).toHaveLength(3);
  await vi.advanceTimersByTimeAsync(6000);
  const final = session.getState().search;
  expect(final.phase).toBe("ready");
  expect(final.works.find((w) => w.title === "Єретик")?.editions).toHaveLength(
    2
  );
  expect(requests).toHaveLength(1);
  expect(requests[0]).toContain("&stream=1&reuseWorks=1");
  expect(hosts.sort()).toEqual([
    "archive.org",
    "knigi-online.com.ua",
    "sluhay.com.ua",
  ]);
  const old = api.workSearch("Єретик");
  await vi.advanceTimersByTimeAsync(6000);
  expect(await old).toEqual({ works: final.works, failedSources: [] });
  session.dispose();
});

it("debounces, aborts, ignores late rows and leaves a filtered search on JSON", async () => {
  const { requests, hosts, signals } = network(6000);
  const session = createCatalogSession();
  for (const query of ["Є", "Єр", "Єре"]) {
    session.setIntent({ query, source: "all" });
    await vi.advanceTimersByTimeAsync(150);
  }
  expect(requests).toHaveLength(0);
  await vi.advanceTimersByTimeAsync(300);
  expect(session.getState().visibleSearch).toHaveLength(3);
  session.setIntent({ query: "Єретик", source: "sluhayua" });
  expect(signals[0].aborted).toBe(true);
  expect(session.getState().visibleSearch).toHaveLength(0);
  await vi.advanceTimersByTimeAsync(6500);
  expect(requests).toHaveLength(2);
  expect(requests[1]).toMatch(/&source=sluhayua$/);
  expect(hosts.slice(3)).toEqual(["sluhay.com.ua"]);
  expect(session.getState().visibleSearch).toHaveLength(2);
  session.dispose();
});

it("keeps successful Works and marks only the hung Source at the original deadline", async () => {
  const { signals } = network(20000);
  const session = createCatalogSession();
  session.setIntent({ query: "Єретик", source: "all" });
  await vi.advanceTimersByTimeAsync(15399);
  expect(session.getState().search.phase).toBe("pending");
  await vi.advanceTimersByTimeAsync(1);
  expect(signals[0].aborted).toBe(true);
  expect(session.getState().search).toMatchObject({
    phase: "ready",
    failedSources: ["librivox"],
  });
  expect(session.getState().visibleSearch).toHaveLength(3);
  session.dispose();
});

it("accepts an old Worker without retrying", async () => {
  const fetcher = vi.fn(async () =>
    Response.json({ ok: true, data: { works: [] } })
  );
  vi.stubGlobal("fetch", fetcher);
  expect(await api.workSearch("море", undefined, undefined, vi.fn())).toEqual({
    works: [],
  });
  expect(fetcher).toHaveBeenCalledTimes(1);
});

it("keeps the last complete frame across split UTF-8 and a truncated connection", async () => {
  vi.useFakeTimers();
  const page: UnifiedWorkPage = {
    works: [
      { id: "а", title: "Море", author: "Автор", mergeKey: "а", editions: [] },
    ],
  };
  const bytes = new TextEncoder().encode(
    JSON.stringify({ page, missing: ["librivox"], done: false }) + "\n{"
  );
  vi.stubGlobal(
    "fetch",
    async () =>
      new Response(
        new ReadableStream({
          start(c) {
            for (const byte of bytes) c.enqueue(Uint8Array.of(byte));
            c.close();
          },
        }),
        { headers: { "content-type": "application/x-ndjson" } }
      )
  );
  const session = createCatalogSession();
  session.setIntent({ query: "море", source: "all" });
  await vi.advanceTimersByTimeAsync(500);
  expect(session.getState().search).toEqual({
    ...page,
    phase: "ready",
    failedSources: ["librivox"],
  });
  session.dispose();
});

const ids: SourceId[] = ["sluhayua", "librivox", "knigionline"];
const cards = Array.from({ length: 30 }, (_, i) => ({
  title: "Твір " + i,
  author: "Автор",
  url: "https://example.org/" + i,
}));

async function frames(
  results: WorkSearchSourceResult[],
  order: number[],
  reuse: boolean
) {
  const resolve: ((value: WorkSearchSourceResult) => void)[] = [];
  const searches = results.map(
    (_, i) =>
      new Promise<WorkSearchSourceResult>((done) => {
        resolve[i] = done;
      })
  );
  const response = await workSearchResponse(ids, searches, true, reuse);
  for (const i of order) resolve[i](results[i]);
  return (await response.text()).trim().split("\n");
}

async function interrupted(lines: string[], count: number) {
  const progress: unknown[] = [];
  const body =
    lines
      .slice(0, count)
      .map((line) => line + "\n")
      .join("") + "{";
  const final = await readSearchStream(new Response(body), (page, missing) =>
    progress.push({ page, missing })
  );
  return { progress, final };
}

it("reuses only identical Works and preserves every interrupted prefix in any source order", async () => {
  for (const last of [
    { cards: [], failed: true },
    { cards: [], failed: false },
    { cards: [{ ...cards[0], narrator: "Інший голос" }], failed: false },
  ]) {
    const results = [
      { sourceId: ids[0], cards, failed: false },
      {
        sourceId: ids[1],
        cards: [{ ...cards[0], title: "Ще один" }],
        failed: false,
      },
      { sourceId: ids[2], ...last },
    ];
    for (const order of [
      [0, 1, 2],
      [0, 2, 1],
      [1, 0, 2],
      [1, 2, 0],
      [2, 0, 1],
      [2, 1, 0],
    ]) {
      const full = await frames(results, order, false);
      const compact = await frames(results, order, true);
      expect(full).toHaveLength(3);
      expect(
        full.every((line) => Array.isArray(JSON.parse(line).page.works))
      ).toBe(true);
      expect(compact).toHaveLength(3);
      expect(compact[0]).toBe(full[0]);
      compact.forEach((line, i) => {
        const answered = order.slice(0, i + 1);
        const failed = answered.filter((j) => results[j].failed);
        const { page, missing, done } = JSON.parse(line);
        expect(missing).toEqual(
          ids.filter((_, j) => !answered.includes(j) || failed.includes(j))
        );
        expect(page.failedSources).toEqual(failed.map((j) => ids[j]));
        expect(done).toBe(i === 2);
      });
      if (order[0] === 0 && order[1] === 1) {
        expect(JSON.parse(compact[1]).page).toEqual({
          reuseWorks: true,
          nextCursor: "30",
          failedSources: [],
        });
        expect(JSON.parse(compact[2]).page.reuseWorks).toBe(
          last.cards.length ? undefined : true
        );
      }
      for (let count = 0; count <= 3; count++) {
        expect(await interrupted(compact, count)).toStrictEqual(
          await interrupted(full, count)
        );
      }
    }
  }
});

it("rejects a reference before a full page", async () => {
  const progress = vi.fn();
  expect(
    await readSearchStream(
      new Response('{"page":{"reuseWorks":true},"missing":[],"done":true}\n'),
      progress
    )
  ).toBeNull();
  expect(progress).not.toHaveBeenCalled();
});

it.each(["replace", "nested", "late"])(
  "isolates mutable progress pages like full frames (%s)",
  async (mutation) => {
    const results = ids.map((sourceId, i) => ({
      sourceId,
      cards: i === 0 ? cards.slice(0, 1) : [],
      failed: i === 2,
    }));
    async function observe(reuse: boolean) {
      const lines = await frames(results, [0, 1, 2], reuse);
      const pages: UnifiedWorkPage[] = [];
      const seen: unknown[] = [];
      const final = await readSearchStream(
        new Response(lines.join("\n") + "\n"),
        (page, missing) => {
          pages.push(page);
          seen.push(structuredClone({ page, missing }));
          if (mutation === "replace") page.works = [];
          if (
            mutation === "nested" ||
            (mutation === "late" && pages.length === 2)
          ) {
            const work = (mutation === "late" ? pages[0] : page).works[0];
            work.title = "Зміна";
            work.editions[0].narrator = "Зміна";
            work.editions[0].sources[0].url = "Зміна";
          }
        }
      );
      expect(pages).toHaveLength(2);
      if (mutation === "late") pages[1].works[0].title = "Після завершення";
      return { seen, pages, final };
    }
    const full = await observe(false);
    expect(full.final?.works[0].title).toBe(cards[0].title);
    expect(await observe(true)).toStrictEqual(full);
  }
);

it("uses the latest full frame after a change of Works", async () => {
  const results = ids.map((sourceId, i) => ({
    sourceId,
    cards: cards.slice(i, i === 2 ? i : i + 1),
    failed: false,
  }));
  const compact = await frames(results, [0, 1, 2], true);
  expect(JSON.parse(compact[2]).page.reuseWorks).toBe(true);
  expect(await interrupted(compact, 3)).toStrictEqual(
    await interrupted(await frames(results, [0, 1, 2], false), 3)
  );
});
