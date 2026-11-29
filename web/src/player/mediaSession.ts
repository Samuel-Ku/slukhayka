/**
 * spec-43/T5 (pre-work engine slice) — the safe Media Session wrapper for
 * the Web Client: lock-screen / OS-level play-pause and track controls over
 * the engine's callbacks. A thin, degrade-never glue layer — on any browser
 * without `navigator.mediaSession` (or where an action is unsupported) it
 * is a no-op, never a crash. The T5 UI wiring calls it whenever now-playing
 * metadata changes.
 *
 * #1842 — the OS surface gets Android's honest triple (`AudioPlayerManager`
 * `buildMediaItem`): track title = the current Chapter, artist = the Work's
 * author (the Work title only as the honest authorless fallback), album =
 * the Work title. The Work/author/Chapter names are content data (ADR-0029)
 * and pass through verbatim; the chapter counter that rides the title is
 * chrome text, so it comes from the typed uk/en dictionary by the UI locale.
 */
import { translate, type UiLocale } from '../i18n/strings'

export interface NowPlayingMetadata {
  /** The current Chapter's title, verbatim; empty when the Chapter is unnamed. */
  chapterTitle: string
  /** The Work's author line, verbatim; the artist slot with an honest fallback. */
  author: string
  /** The Work's title, verbatim; the album slot. */
  workTitle: string
  /** 0-based index of the current Chapter. */
  chapterIndex: number
  /** Total Chapters in the loaded Edition. */
  chapterCount: number
  /** The UI locale that owns the chapter-counter chrome text (ADR-0029). */
  locale: UiLocale
}

/** The three fields the OS media surface renders, already decided. */
export interface MediaSessionFields {
  title: string
  artist: string
  album: string
}

/**
 * The one metadata decision: Android's triple plus the localized chapter
 * counter on the title line (the OS surface has no fourth slot). Pure, so
 * both the mapping and the locale honesty are directly assertable.
 */
export function mediaSessionFields(metadata: NowPlayingMetadata): MediaSessionFields {
  const counter = translate(metadata.locale, 'chapterOfTotal', {
    n: metadata.chapterIndex + 1,
    total: metadata.chapterCount,
  })
  const author = metadata.author.trim()
  return {
    title: metadata.chapterTitle !== '' ? `${metadata.chapterTitle} · ${counter}` : counter,
    // An author is never fabricated: a blank author line falls back to the
    // Work's title, exactly like Android's `author.ifBlank { title }`.
    artist: author !== '' ? metadata.author : metadata.workTitle,
    album: metadata.workTitle,
  }
}

export interface MediaSessionHandlers {
  onPlay: () => void
  onPause: () => void
  onPreviousTrack: () => void
  onNextTrack: () => void
}

type MediaAction = 'play' | 'pause' | 'previoustrack' | 'nexttrack'

function hasMediaSessionSupport(): boolean {
  const nav = (globalThis as { navigator?: Navigator }).navigator
  return nav !== undefined && 'mediaSession' in nav
}

export function updateNowPlaying(metadata: NowPlayingMetadata, handlers: MediaSessionHandlers): void {
  if (!hasMediaSessionSupport()) return
  try {
    const session = (globalThis as { navigator?: Navigator }).navigator!.mediaSession
    if (typeof globalThis.MediaMetadata === 'function') {
      session.metadata = new globalThis.MediaMetadata(mediaSessionFields(metadata))
    }
    const bindings: Array<[MediaAction, () => void]> = [
      ['play', handlers.onPlay],
      ['pause', handlers.onPause],
      ['previoustrack', handlers.onPreviousTrack],
      ['nexttrack', handlers.onNextTrack],
    ]
    for (const [action, callback] of bindings) {
      try {
        session.setActionHandler(action, callback)
      } catch {
        // this action unsupported on this browser — the rest still wire
      }
    }
  } catch {
    // degrade-never: media session is a garnish, never a requirement
  }
}
