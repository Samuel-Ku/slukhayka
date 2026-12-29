import { afterEach, expect, it, vi } from 'vitest'

vi.mock('workbox-precaching', () => ({
  precacheAndRoute: vi.fn(),
  createHandlerBoundToURL: vi.fn(),
}))

const url = 'https://app.example/audio?u=https%3A%2F%2F4read.org%2F1.mp3'

async function request(headers: HeadersInit = {}): Promise<Response> {
  const addEventListener = vi.fn()
  vi.stubGlobal('self', { addEventListener, skipWaiting: vi.fn(), clients: { claim: vi.fn() } })
  await import('./sw')
  const respondWith = vi.fn()
  addEventListener.mock.calls[0]![1]({ request: new Request(url, { headers }), respondWith })
  return respondWith.mock.calls[0]![0]
}

afterEach(() => {
  vi.unstubAllGlobals()
  vi.resetModules()
})

it('keeps the successful stream when cache access fails', async () => {
  vi.stubGlobal('fetch', async () => new Response('live'))
  vi.stubGlobal('caches', {
    open: vi.fn().mockRejectedValue(new Error('storage denied')),
    match: async () => new Response('stale'),
  })
  expect(await (await request()).text()).toBe('live')
})

it('returns a readable full body for an unsupported offline range', async () => {
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('offline')))
  vi.stubGlobal('caches', { match: async () => new Response('chapter') })
  const response = await request({ Range: 'bytes=0-1,4-5' })
  expect(await response.text()).toBe('chapter')
})
