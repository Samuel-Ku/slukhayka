import { describe, expect, it } from 'vitest'
import { mediaSessionFields, updateNowPlaying, type MediaSessionHandlers } from '../mediaSession'

/**
 * spec-43/T5 — smoke tests over a fake globalThis.navigator: the supported
 * path wires metadata + the four action handlers to the callbacks; a
 * navigator without mediaSession is a silent no-op.
 */

interface CapturedSession {
  metadata: Record<string, string> | null
  handlers: Partial<Record<MediaSessionActionSource, () => void>>
}

type MediaSessionActionSource = 'play' | 'pause' | 'previoustrack' | 'nexttrack'

function installFakeNavigator(supported: boolean): CapturedSession | null {
  const captured: CapturedSession = { metadata: null, handlers: {} }
  const nav = supported
    ? {
        mediaSession: {
          get metadata(): unknown {
            return captured.metadata
          },
          set metadata(value: unknown) {
            captured.metadata = value as Record<string, string>
          },
          setActionHandler(action: string, handler: (() => void) | null): void {
            captured.handlers[action as MediaSessionActionSource] = handler ?? undefined
          },
        },
      }
    : {}
  Object.defineProperty(globalThis, 'navigator', {
    value: nav,
    configurable: true,
    writable: true,
  })
  return supported ? captured : null
}

const handlers: MediaSessionHandlers = {
  onPlay: () => {},
  onPause: () => {},
  onPreviousTrack: () => {},
  onNextTrack: () => {},
}

describe('updateNowPlaying', () => {
  it('wires the four action handlers and metadata when mediaSession exists', () => {
    const captured = installFakeNavigator(true)
    if (captured === null) throw new Error('fake navigator missing')
    const calls: string[] = []
    updateNowPlaying(
      {
        chapterTitle: 'Тіні забутих предків',
        author: 'Михайло Коцюбинський',
        workTitle: 'Тіні забутих предків. Книга',
        chapterIndex: 0,
        chapterCount: 12,
        locale: 'uk',
      },
      {
        onPlay: () => calls.push('play'),
        onPause: () => calls.push('pause'),
        onPreviousTrack: () => calls.push('prev'),
        onNextTrack: () => calls.push('next'),
      }
    )
    expect(captured.handlers.play).toBeTypeOf('function')
    expect(captured.handlers.pause).toBeTypeOf('function')
    expect(captured.handlers.previoustrack).toBeTypeOf('function')
    expect(captured.handlers.nexttrack).toBeTypeOf('function')
    captured.handlers.play?.()
    expect(calls).toEqual(['play'])
  })

  it('is a no-op without mediaSession support', () => {
    installFakeNavigator(false)
    expect(() =>
      updateNowPlaying(
        {
          chapterTitle: 'x',
          author: 'y',
          workTitle: 'z',
          chapterIndex: 0,
          chapterCount: 1,
          locale: 'en',
        },
        handlers
      )
    ).not.toThrow()
    restoreNavigator()
  })
})

describe('#1842 — the OS metadata mapping', () => {
  it('maps the current Chapter, the author and the Work title onto title/artist/album', () => {
    expect(
      mediaSessionFields({
        chapterTitle: 'Глава 2',
        author: 'Леся Українка',
        workTitle: 'Лісова пісня',
        chapterIndex: 1,
        chapterCount: 3,
        locale: 'en',
      })
    ).toEqual({
      title: 'Глава 2 · Chapter 2 of 3',
      artist: 'Леся Українка',
      album: 'Лісова пісня',
    })
  })

  it('falls back to the Work title when the author line is blank', () => {
    expect(
      mediaSessionFields({
        chapterTitle: '',
        author: '  ',
        workTitle: 'Лісова пісня',
        chapterIndex: 0,
        chapterCount: 1,
        locale: 'uk',
      })
    ).toEqual({
      title: 'Розділ 1 з 1',
      artist: 'Лісова пісня',
      album: 'Лісова пісня',
    })
  })
})

function restoreNavigator(): void {
  Object.defineProperty(globalThis, 'navigator', {
    value: undefined,
    configurable: true,
    writable: true,
  })
}
