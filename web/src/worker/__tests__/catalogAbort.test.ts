import { afterEach, expect, it, vi } from "vitest";
import worker from "../index";

afterEach(() => {
  vi.unstubAllGlobals();
});

it.each([
  "work-feed",
  "work-search?q=fr",
  "search-all?q=fr",
  "search?source=sluhayua&q=fr",
])("cancels every upstream fetch for a disconnected %s", async (path) => {
  const client = new AbortController();
  const signals: (AbortSignal | null | undefined)[] = [];
  vi.stubGlobal("fetch", async (_url: string, init: RequestInit) => {
    signals.push(init.signal);
    return new Response("", { status: 503 });
  });
  const result = worker.fetch(
    new Request("https://worker.test/api/" + path, { signal: client.signal }),
    {}
  );
  expect(signals.length).toBeGreaterThan(0);
  expect(signals.every((signal) => signal?.aborted === false)).toBe(true);
  client.abort();
  expect(signals.every((signal) => signal?.aborted)).toBe(true);
  await result;
});

it("keeps the signal and search headers on allowed redirects and refuses foreign hosts", async () => {
  const request = new Request(
    "https://worker.test/api/work-search?source=sluhayua&q=fr"
  );
  const upstream = vi.fn(
    async (_url: string, _init: RequestInit): Promise<Response> =>
      new Response(null, {
        status: 302,
        headers: {
          location:
            upstream.mock.calls.length === 1
              ? "/next"
              : "https://foreign.test/",
        },
      })
  );
  vi.stubGlobal("fetch", upstream);
  const response = await worker.fetch(request, {});
  expect(upstream).toHaveBeenCalledTimes(2);
  expect(upstream.mock.calls[1]).toEqual([
    "https://sluhay.com.ua/next",
    expect.objectContaining({
      redirect: "manual",
      signal: request.signal,
      headers: expect.objectContaining({
        "x-requested-with": "XMLHttpRequest",
      }),
    }),
  ]);
  expect((await response.json()).data.failedSources).toEqual(["sluhayua"]);
});
