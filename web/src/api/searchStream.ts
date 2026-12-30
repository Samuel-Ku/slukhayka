import type { SourceId, UnifiedWorkPage } from "../worker/types";

export type SearchProgress = (
  page: UnifiedWorkPage,
  missing: SourceId[]
) => void;

// A fetch chunk can split a UTF-8 character or contain several snapshots.
// EOF without an explicit final frame is an interrupted search.
export async function readSearchStream(
  response: Response,
  progress: SearchProgress,
  signal?: AbortSignal
): Promise<UnifiedWorkPage | null> {
  const reader = response.body?.getReader();
  if (!reader) return null;
  const cancel = () => {
    void reader.cancel().catch(() => {});
  };
  signal?.addEventListener("abort", cancel);
  const decoder = new TextDecoder();
  let buffer = "";
  let previous: UnifiedWorkPage | undefined;
  try {
    while (!signal?.aborted) {
      const chunk = await reader.read();
      if (chunk.done || signal?.aborted) return null;
      buffer += decoder.decode(chunk.value, { stream: true });
      const lines = buffer.split("\n");
      buffer = lines.pop()!;
      for (const line of lines) {
        const { page: frame, missing, done } = JSON.parse(line);
        const page =
          frame?.reuseWorks === true
            ? {
                works: previous?.works,
                nextCursor: frame.nextCursor,
                failedSources: frame.failedSources,
              }
            : frame;
        if (!Array.isArray(page?.works) || !Array.isArray(missing)) return null;
        if (done === true) return page;
        previous = page;
        progress(page, missing);
      }
    }
    return null;
  } finally {
    signal?.removeEventListener("abort", cancel);
    cancel();
  }
}
