/**
 * Shared play/pause accessible-name composition for the web player surfaces.
 *
 * Mirrors Android `a11y_player_play` / `a11y_player_pause`
 * ("Відтворити. %1$s, %2$s" / "Поставити на паузу. %1$s, %2$s"): the action
 * word first, then the Work title, then the current Chapter title. A blank Work
 * title is treated as absent so no empty fragment or doubled separator survives.
 */
export function composePlayPauseLabel(
  action: string,
  workTitle: string | null | undefined,
  chapterLabel: string
): string {
  const work = (workTitle ?? "").trim();
  if (work.length > 0) {
    return `${action}. ${work}, ${chapterLabel}`;
  }
  return `${action}. ${chapterLabel}`;
}

export function chapterLabelFor(
  title: string | null | undefined,
  index: number,
  fallback: (n: number) => string
): string {
  const trimmed = (title ?? "").trim();
  if (trimmed.length > 0) return title as string;
  return fallback(index + 1);
}
