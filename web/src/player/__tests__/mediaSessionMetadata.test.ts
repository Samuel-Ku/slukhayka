/**
 * #1842 — the web media session publishes the honest Android triple:
 * track title = the current Chapter, artist = the Work's author (Work title
 * only as the honest fallback when the author line is blank), album = the
 * Work's title. The chapter counter that rides the title is chrome text and
 * comes from the typed uk/en dictionary by the current UI locale (ADR-0029);
 * the Work/author/chapter names pass through verbatim in every locale.
 *
 * Pinned through the external playback interface (`AudioEngine.loadBook` /
 * `nextChapter`) over a controlled media adapter, a fake OS media session and
 * a fake `MediaMetadata`, with the engine's own now-playing payload asserted
 * directly through the media-session seam.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('../mediaSession', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../mediaSession')>()
  return { ...actual, updateNowPlaying: vi.fn(actual.updateNowPlaying) }
})

import { AudioEngine, AUTO_BOOKMARK_NOTE } from '../audioEngine'
import { updateNowPlaying, type NowPlayingMetadata } from '../mediaSession'
import { LocalListeningStateStore, type StorageLike } from '../localState'
import { STRINGS } from '../../i18n/strings'
import { setUiLocale } from '../../i18n/locale'
import type { Chapter } from '../../worker/types'
import type { PlayerBookmark, PlayerBookmarkInput, PlayerBookmarksStore } from '../bookmarks'

class MapStorage implements StorageLike {
  private readonly map = new Map<string, string>()
  getItem(key: string): string | null {
    return this.map.get(key) ?? null
  }
  setItem(key: string, value: string): void {
    this.map.set(key, value)
  }
  removeItem(key: string): void {
    this.map.delete(key)
  }
}

class FakeAudio extends EventTarget {
  src = ''
  ended = false
  currentTime = 0
  playbackRate = 1
  play(): Promise<void> {
    this.dispatchEvent(new Event('playing'))
    return Promise.resolve()
  }
  pause(): void {}
  load(): void {
    this.ended = false
    this.currentTime = 0
  }
  removeAttribute(name: string): void {
    if (name === 'src') this.src = ''
  }
}

interface CapturedMetadata {
  title?: string
  artist?: string
  album?: string
}

interface CapturedSession {
  metadata: CapturedMetadata | null
  handlers: Record<string, (() => void) | undefined>
}

function installFakeMediaSession(): CapturedSession {
  const captured: CapturedSession = { metadata: null, handlers: {} }
  Object.defineProperty(globalThis, 'navigator', {
    value: {
      mediaSession: {
        get metadata(): CapturedMetadata | null {
          return captured.metadata
        },
        set metadata(value: CapturedMetadata | null) {
          captured.metadata = value
        },
        setActionHandler(action: string, handler: (() => void) | null): void {
          captured.handlers[action] = handler ?? undefined
        },
      },
    },
    configurable: true,
    writable: true,
  })
  return captured
}

function installFakeMediaMetadata(): void {
  class FakeMediaMetadata {
    constructor(init: Record<string, string>) {
      Object.assign(this, init)
    }
  }
  Object.defineProperty(globalThis, 'MediaMetadata', {
    value: FakeMediaMetadata,
    configurable: true,
    writable: true,
  })
}

const CHAPTERS: Chapter[] = [
  { title: 'Тіні забутих предків', streamUrl: 'https://audio.example/1.mp3', durationSeconds: 600 },
  { title: 'Глава друга', streamUrl: 'https://audio.example/2.mp3', durationSeconds: 300 },
]

const WORK_TITLE = 'Книга'
const AUTHOR = 'Михайло Коцюбинський'

const detail = (chapters: Chapter[] = CHAPTERS, author = AUTHOR) => ({
  title: WORK_TITLE,
  author,
  chapters,
  editionId: 'ed-media',
  workId: 'Книга|Автор',
})

function makeEngine(bookmarks: PlayerBookmarksStore | null = null): { engine: AudioEngine; audio: FakeAudio } {
  const engine = new AudioEngine({
    relayBase: '/api',
    store: new LocalListeningStateStore(new MapStorage()),
    bookmarks,
  })
  const audio = new FakeAudio()
  engine.attachAudio(audio as unknown as HTMLAudioElement)
  return { engine, audio }
}

/** The engine's latest now-playing payload, asserted directly at the seam. */
function lastPayload(): NowPlayingMetadata {
  const calls = vi.mocked(updateNowPlaying).mock.calls
  const last = calls.at(-1)
  if (last === undefined) throw new Error('updateNowPlaying was never called')
  return last[0]
}

let captured: CapturedSession

beforeEach(() => {
  vi.mocked(updateNowPlaying).mockClear()
  captured = installFakeMediaSession()
  installFakeMediaMetadata()
})

afterEach(() => {
  vi.useRealTimers()
  Object.defineProperty(globalThis, 'navigator', {
    value: undefined,
    configurable: true,
    writable: true,
  })
  delete (globalThis as { MediaMetadata?: unknown }).MediaMetadata
})

describe('#1842 AC-1 — the honest triple for a Work with a known author', () => {
  it('publishes the current Chapter, the author and the Work title on an English interface', async () => {
    setUiLocale('en')
    const { engine } = makeEngine()

    await engine.loadBook(detail(), 0)

    const payload = lastPayload()
    expect(payload).toMatchObject({
      chapterTitle: 'Тіні забутих предків',
      author: AUTHOR,
      workTitle: WORK_TITLE,
      chapterIndex: 0,
      chapterCount: 2,
      locale: 'en',
    })
    // The OS surface: chapter title, author, book title — Android's triple.
    expect(captured.metadata?.artist).toBe(AUTHOR)
    expect(captured.metadata?.album).toBe(WORK_TITLE)
    expect(captured.metadata?.title).toContain('Тіні забутих предків')
  })
})

describe('#1842 AC-2 — the honest authorless fallback', () => {
  it('falls back to the Work title when the author line is blank', async () => {
    setUiLocale('uk')
    const { engine } = makeEngine()

    await engine.loadBook(detail(CHAPTERS, '   '), 0)

    expect(lastPayload().author).toBe('   ')
    expect(captured.metadata?.artist).toBe(WORK_TITLE)
    expect(captured.metadata?.album).toBe(WORK_TITLE)
  })

  it('uses the author when it is present, never the Work title', async () => {
    setUiLocale('uk')
    const { engine } = makeEngine()

    await engine.loadBook(detail(), 0)

    expect(captured.metadata?.artist).toBe(AUTHOR)
    expect(captured.metadata?.artist).not.toBe(WORK_TITLE)
  })
})

describe('#1842 AC-3 — the chapter counter is chrome text owned by the UI locale', () => {
  it('carries the English counter on an English interface', async () => {
    setUiLocale('en')
    const { engine } = makeEngine()

    await engine.loadBook(detail(), 0)

    expect(captured.metadata?.title).toContain('Chapter 1 of 2')
    // The copy is the dictionary's, not a literal in the engine.
    expect((STRINGS.en as Record<string, string>).chapterOfTotal).toBe('Chapter {n} of {total}')
  })

  it('carries «Розділ N з M» on a Ukrainian interface', async () => {
    setUiLocale('uk')
    const { engine } = makeEngine()

    await engine.loadBook(detail(), 1, { forceChapter: true })

    expect(captured.metadata?.title).toContain('Розділ 2 з 2')
    expect((STRINGS.uk as Record<string, string>).chapterOfTotal).toBe('Розділ {n} з {total}')
  })
})

describe('#1842 AC-4 — a Chapter transition republishes the metadata', () => {
  it('follows the Chapter actually being heard without reloading the Edition', async () => {
    setUiLocale('en')
    const { engine, audio } = makeEngine()
    await engine.loadBook(detail(), 0)
    const url = audio.src

    engine.nextChapter()

    expect(engine.getState().chapterIndex).toBe(1)
    expect(audio.src).toBe(CHAPTERS[1].streamUrl)
    const payload = lastPayload()
    expect(payload).toMatchObject({ chapterTitle: 'Глава друга', chapterIndex: 1, chapterCount: 2 })
    expect(captured.metadata?.title).toContain('Глава друга')
    expect(captured.metadata?.title).toContain('Chapter 2 of 2')
    expect(captured.metadata?.artist).toBe(AUTHOR)
    expect(captured.metadata?.album).toBe(WORK_TITLE)
    expect(url).not.toBe(audio.src)
  })
})

describe('#1842 AC-5 — content data is never localized', () => {
  it('passes the Work title, author and Chapter titles through verbatim under both locales', async () => {
    for (const locale of ['en', 'uk'] as const) {
      vi.mocked(updateNowPlaying).mockClear()
      setUiLocale(locale)
      const { engine } = makeEngine()

      await engine.loadBook(detail(), 0)

      expect(lastPayload()).toMatchObject({
        chapterTitle: 'Тіні забутих предків',
        author: AUTHOR,
        workTitle: WORK_TITLE,
      })
      expect(captured.metadata?.artist).toBe(AUTHOR)
      expect(captured.metadata?.album).toBe(WORK_TITLE)
    }
  })
})

describe('#1842 AC-6 — the auto-bookmark reuses the locale-honest chapter label', () => {
  function fakeBookmarks(): { store: PlayerBookmarksStore; added: PlayerBookmarkInput[] } {
    const added: PlayerBookmarkInput[] = []
    const store = {
      add: async (input: PlayerBookmarkInput): Promise<PlayerBookmark> => {
        added.push(input)
        return { ...input, id: 'b1', createdAt: 1 }
      },
    } as unknown as PlayerBookmarksStore
    return { store, added }
  }

  const UNNAMED: Chapter[] = [{ title: '', streamUrl: 'https://audio.example/1.mp3', durationSeconds: 60 }]

  it('labels an unnamed Chapter from the dictionary under both locales, note verbatim', async () => {
    for (const [locale, label] of [
      ['en', 'Chapter 1'],
      ['uk', 'Розділ 1'],
    ] as const) {
      vi.mocked(updateNowPlaying).mockClear()
      setUiLocale(locale)
      const { store, added } = fakeBookmarks()
      const { engine } = makeEngine(store)
      vi.useFakeTimers()
      await engine.loadBook(detail(UNNAMED), 0, { forceChapter: true })
      engine.setSleepTimer(1)
      vi.advanceTimersByTime(61_000)

      expect(added).toHaveLength(1)
      expect(added[0]).toMatchObject({
        chapterIndex: 0,
        chapterTitle: label,
        note: AUTO_BOOKMARK_NOTE,
      })
      vi.useRealTimers()
    }
  })
})
