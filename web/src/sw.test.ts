import { afterEach, expect, it, vi } from 'vitest'

vi.mock('workbox-precaching', () => ({
  precacheAndRoute: vi.fn(),
  createHandlerBoundToURL: vi.fn(),
}))

const url = 'https://app.example/audio?u=https%3A%2F%2F4read.org%2F1.mp3'

async function worker() {
  const addEventListener = vi.fn()
  vi.stubGlobal('self', { addEventListener, skipWaiting: vi.fn(), clients: { claim: vi.fn() } })
  await import('./sw')
  return addEventListener.mock.calls[0]![1]
}

async function request(headers: HeadersInit = {}): Promise<Response> {
  const listener = await worker()
  const respondWith = vi.fn()
  const waitUntil = vi.fn()
  listener({ request: new Request(url, { headers }), respondWith, waitUntil })
  await waitUntil.mock.calls[0]?.[0]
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

it('retains the latest twelve full relay responses and keeps eviction alive', async () => {
  const saved = new Map<string, Response>()
  const key = (r: Request | string) => typeof r === 'string' ? r : r.url
  vi.stubGlobal('caches', { open: async () => ({
    put: async (r: Request, response: Response) => saved.set(key(r), response),
    keys: async () => [...saved.keys()].map(u => new Request(u)),
    delete: async (r: Request | string) => saved.delete(key(r)),
  }) })
  vi.stubGlobal('fetch', async () => new Response('audio'))
  const listener = await worker()
  const urls = Array.from({ length: 13 }, (_, i) => url + '&chapter=' + i)
  for (const chapter of urls) {
    const respondWith = vi.fn()
    const waitUntil = vi.fn()
    listener({ request: new Request(chapter), respondWith, waitUntil })
    expect(waitUntil).toHaveBeenCalledOnce()
    const response = await respondWith.mock.calls[0]![0]
    expect(await response.text()).toBe('audio')
    await waitUntil.mock.calls[0]![0]
  }
  expect([...saved.keys()]).toEqual(urls.slice(1))
})
