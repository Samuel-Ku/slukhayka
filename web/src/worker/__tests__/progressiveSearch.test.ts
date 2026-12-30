import { afterEach, expect, it, vi } from "vitest";
import { api } from "../../api/client";
import { createCatalogSession } from "../../ui/catalogSession";
import worker from "../index";
import sluhay from "../fixtures/sluhayua-search.json?raw";
import knigi from "../fixtures/knigionline-search.html?raw";
import archive from "../fixtures/librivox-archive-search.json";
import type { UnifiedWorkPage } from "../types";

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
