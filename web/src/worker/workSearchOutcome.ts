import type { SourceId } from "./types";
import { mergeWorkFeed, type SourceCards } from "./workFeed";

/**
 * #1508 — the pieces of a multi-source search, including the ones that FAILED.
 *
 * The route keeps using `Promise.allSettled`, because one dead Source must not
 * discard the others. What used to be missing is the second half of that
 * sentence: a rejected Source or a parser that threw is a FACT the web client
 * must see (ADR-0034 parity), not an invisible absence. This helper is the one
 * place that decides which requested id counts as failed, so the honesty rule
 * is testable without a network or a Worker fetch.
 */
export interface WorkSearchSourceResult {
  sourceId: SourceId;
  cards: SourceCards["cards"];
  /** The Source answered nothing or its parser threw. */
  failed: boolean;
}

export interface WorkSearchOutcome {
  /** Sources that answered with parseable cards (possibly zero cards). */
  sources: SourceCards[];
  /** Requested Sources that did not contribute a trustworthy answer. */
  failedSources: SourceId[];
}

export function collectWorkSearchOutcome(
  requested: readonly SourceId[],
  settled: readonly PromiseSettledResult<WorkSearchSourceResult>[]
): WorkSearchOutcome {
  const sources: SourceCards[] = [];
  const failedSources: SourceId[] = [];
  settled.forEach((result, index) => {
    const sourceId = requested[index];
    if (sourceId === undefined) return;
    if (result.status === "rejected") {
      failedSources.push(sourceId);
      return;
    }
    if (result.value.failed) {
      failedSources.push(result.value.sourceId);
      return;
    }
    sources.push({
      sourceId: result.value.sourceId,
      cards: result.value.cards,
    });
  });
  return { sources, failedSources };
}

// A snapshot replaces the previous page. Replaying in registry order keeps
// the 30-Work limit, Edition grouping and source priority identical to JSON.
export async function workSearchResponse(
  ids: SourceId[],
  searches: Promise<WorkSearchSourceResult>[],
  stream: boolean,
  reuseWorks = false
): Promise<Response> {
  if (!stream) {
    const { sources, failedSources } = collectWorkSearchOutcome(
      ids,
      await Promise.allSettled(searches)
    );
    return Response.json({
      ok: true,
      data: { ...mergeWorkFeed(sources), failedSources },
    });
  }
  let cancelled = false;
  const encoder = new TextEncoder();
  const body = new ReadableStream<Uint8Array>({
    cancel() {
      cancelled = true;
    },
    async start(controller) {
      const settled: PromiseSettledResult<WorkSearchSourceResult>[] = [];
      let remaining = searches.length;
      let previousWorks: string | undefined;
      let previousCursor: string | undefined;
      const publish = (index?: number) => {
        if (cancelled) return;
        const { sources, failedSources } = collectWorkSearchOutcome(
          ids,
          settled
        );
        const result = index === undefined ? undefined : settled[index];
        const addsCards =
          result?.status === "fulfilled" &&
          !result.value.failed &&
          result.value.cards.length > 0;
        // An empty answer still changes missing. A failure changes failedSources.
        // Neither can change the previous Works or cursor.
        let page;
        if (reuseWorks && previousWorks !== undefined && !addsCards) {
          page = {
            reuseWorks: true,
            nextCursor: previousCursor,
            failedSources,
          };
        } else {
          const { works, nextCursor } = mergeWorkFeed(sources);
          const encoded =
            reuseWorks && works.length ? JSON.stringify(works) : undefined;
          page =
            encoded !== undefined && encoded === previousWorks
              ? { reuseWorks: true, nextCursor, failedSources }
              : { works, nextCursor, failedSources };
          previousWorks = encoded;
          previousCursor = nextCursor;
        }
        // If the connection ends here, pending Sources also failed to answer.
        const missing = ids.filter(
          (id, i) => !settled[i] || failedSources.includes(id)
        );
        controller.enqueue(
          encoder.encode(
            JSON.stringify({ page, missing, done: remaining === 0 }) + "\n"
          )
        );
      };
      await Promise.all(
        searches.map(async (search, i) => {
          [settled[i]] = await Promise.allSettled([search]);
          --remaining;
          publish(i);
        })
      );
      if (!cancelled) {
        if (!searches.length) publish();
        controller.close();
      }
    },
  });
  return new Response(body, {
    headers: {
      "content-type": "application/x-ndjson; charset=utf-8",
      "cache-control": "no-store, no-transform",
    },
  });
}
