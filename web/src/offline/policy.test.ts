/**
 * W6.2 — the caching policy, pinned: only full relay responses are cached,
 * Range asks are answered offline with a synthesized 206, and the cache
 * stays bounded by the «recently listened» cap.
 */
import { describe, expect, it } from 'vitest'
import {
  AUDIO_CACHE_MAX_ENTRIES,
  buildRangeResponse,
  evictToMax,
  isRelayAudioUrl,
  parseRange,
  relayTargetOf,
  shouldCacheResponse,
} from './policy'

const RELAY = 'https://app.example/audio?u=https%3A%2F%2F4read.org%2Fuploads%2Faudio%2F1.mp3'
const DIRECT = 'https://4read.org/uploads/audio/1.mp3'

describe('isRelayAudioUrl', () => {
  it('recognizes the relay route in dev (/api/audio) and prod (/audio)', () => {
    expect(isRelayAudioUrl('https://app.example/api/audio?u=x')).toBe(true)
    expect(isRelayAudioUrl('https://app.example/audio?u=x')).toBe(true)
    expect(isRelayAudioUrl(DIRECT)).toBe(false)
    expect(isRelayAudioUrl('https://app.example/index.html')).toBe(false)
  })
})

describe('relayTargetOf', () => {
  it('extracts the direct stream URL behind the relay', () => {
    expect(relayTargetOf(RELAY)).toBe(DIRECT)
    expect(relayTargetOf(DIRECT)).toBeNull()
  })
})

describe('shouldCacheResponse', () => {
  it('caches only full 200 relay responses', () => {
    expect(shouldCacheResponse(RELAY, 200, null)).toBe(true)
    expect(shouldCacheResponse(RELAY, 206, null)).toBe(false)
    expect(shouldCacheResponse(RELAY, 200, 'bytes=0-')).toBe(false)
    expect(shouldCacheResponse(DIRECT, 200, null)).toBe(false)
  })
})

describe('parseRange', () => {
  it('parses open and closed byte ranges', () => {
    expect(parseRange('bytes=0-', 1000)).toEqual({ start: 0, end: 999 })
    expect(parseRange('bytes=100-199', 1000)).toEqual({ start: 100, end: 199 })
    expect(parseRange('bytes=100-', 1000)).toEqual({ start: 100, end: 999 })
  })

  it('parses suffix ranges as the last N bytes', () => {
    expect(parseRange('bytes=-500', 1000)).toEqual({ start: 500, end: 999 })
  })

  it('rejects malformed or unsatisfiable ranges honestly', () => {
    expect(parseRange('bytes=abc', 1000)).toBeNull()
    expect(parseRange('bytes=2000-', 1000)).toBeNull()
    expect(parseRange('bytes=100-50', 1000)).toBeNull()
    expect(parseRange('bytes=0-0', 0)).toBeNull()
  })
})

describe('buildRangeResponse', () => {
  const bytes = new Uint8Array([0, 1, 2, 3, 4, 5, 6, 7, 8, 9])

  it.each([
    ['bytes=3-6', 3, 6],
    ['bytes=9-', 9, 9],
    ['bytes=7-99', 7, 9],
    ['bytes=-4', 6, 9],
    ['bytes=-20', 0, 9],
  ] as const)('serves exactly %s from the cached body', async (header, start, end) => {
    const cached = new Response(bytes, { headers: { 'Content-Type': 'audio/ogg' } })
    const response = await buildRangeResponse(cached, header)
    expect(response.status).toBe(206)
    expect(response.headers.get('Content-Range')).toBe(`bytes ${start}-${end}/10`)
    expect(response.headers.get('Content-Length')).toBe(String(end - start + 1))
    expect(response.headers.get('Content-Type')).toBe('audio/ogg')
    expect(response.headers.get('Accept-Ranges')).toBe('bytes')
    expect(new Uint8Array(await response.arrayBuffer())).toEqual(bytes.slice(start, end + 1))
  })

  it('defaults to MPEG when the cache has no MIME type', async () => {
    const response = await buildRangeResponse(new Response(bytes), 'bytes=0-0')
    expect(response.headers.get('Content-Type')).toBe('audio/mpeg')
  })

  it.each(['', 'bytes=abc', 'bytes=-', 'bytes=10-', 'bytes=5-3', 'bytes=-0', 'bytes=0-1,4-5'])(
    'keeps the full response readable for %s',
    async (header) => {
      const cached = new Response(bytes, { statusText: 'OK', headers: { ETag: '"v1"' } })
      const response = await buildRangeResponse(cached, header)
      expect(response.status).toBe(200)
      expect(response.statusText).toBe('OK')
      expect(response.headers.get('ETag')).toBe('"v1"')
      expect(response.headers.has('Content-Range')).toBe(false)
      expect(new Uint8Array(await response.arrayBuffer())).toEqual(bytes)
    },
  )

  it('cannot serve a suffix of an empty chapter', async () => {
    const response = await buildRangeResponse(new Response(new Uint8Array()), 'bytes=-1')
    expect(response.status).toBe(200)
    expect(await response.text()).toBe('')
  })

  it('passes through bodyless and unsuccessful responses untouched', async () => {
    for (const cached of [new Response(null), new Response('missing', { status: 404 })]) {
      expect(await buildRangeResponse(cached, 'bytes=0-')).toBe(cached)
      expect(cached.bodyUsed).toBe(false)
    }
  })
})

describe('evictToMax', () => {
  it('keeps the newest entries (keys arrive in insertion order)', () => {
    const keys = ['a', 'b', 'c', 'd', 'e']
    expect(evictToMax(keys, 3)).toEqual(['a', 'b'])
    expect(evictToMax(keys, AUDIO_CACHE_MAX_ENTRIES)).toEqual([])
    expect(evictToMax([], 3)).toEqual([])
  })
})