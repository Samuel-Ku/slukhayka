package com.slukhayka.audiobooks.player

/**
 * #1571 — the pure decision behind the player's scrub preview.
 *
 * While a finger is down the chapter slider follows it and the chapter time is
 * rendered from the local fraction; the player (and the progress write that
 * follows every `seekTo`) hears only the release, as ONE seek. This module owns
 * the fraction → position mapping: the label asks [previewSeconds], the release
 * commits [commitPositionMs], and both are fed the SAME exact
 * `playerState.durationMs` — the screen derives the displayed whole seconds from
 * it and hands it to both sides. Because the preview is the commit truncated to
 * the second, the time under the finger is the second the seek lands in; feeding
 * a duration already truncated to seconds on one side would let the two answers
 * differ by a second for durations that are not a whole number of seconds.
 *
 * Since #1769 (slk-20261129-538f06) the player has ONE adjustable control — the
 * book bar — and it spans chapters, so its commit goes through
 * `calculateBookSeekTarget`/`prepareChapter` instead of this module. The
 * preview half is still the same rule: the bar feeds the fraction and the
 * honest book total (whole seconds) to [previewSeconds], so the second under
 * the finger is the second the book seek lands in. This module never calls the
 * player manager.
 *
 * Out-of-range input is clamped, not trusted: a fraction below 0 or above 1,
 * and a non-positive duration (an unknown chapter length — the slider is
 * disabled then, but the rule holds at the door too), both answer with a
 * position the player can accept.
 */
object SeekSession {

    /** The chapter position the drag fraction stands for, in milliseconds. */
    fun commitPositionMs(fraction: Float, chapterDurationMs: Long): Long {
        if (chapterDurationMs <= 0L) return 0L
        return (fraction.coerceIn(0f, 1f) * chapterDurationMs)
            .toLong()
            .coerceIn(0L, chapterDurationMs)
    }

    /**
     * The value the time label shows while the finger is down, in seconds: the
     * same position [commitPositionMs] returns, truncated to the second.
     */
    fun previewSeconds(fraction: Float, chapterDurationMs: Long): Long =
        commitPositionMs(fraction, chapterDurationMs) / 1_000L
}
