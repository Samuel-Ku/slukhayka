import { afterEach, expect, it, vi } from 'vitest'
import worker from '../index'
import { encodeWorkFeedCursor } from '../workFeedCursor'
import book from '../fixtures/audiobookmp3-book-page.html?raw'
import playlist from '../fixtures/audiobookmp3-playlist.json?raw'
import catalog from '../fixtures/audiobookmp3-homepage.html?raw'

afterEach(() => { vi.unstubAllGlobals() })

const get = (path: string) => worker.fetch(new Request('https://worker.test/api/' + path), {})

it('reports an offline feed as failed even when the cursor has exhausted other sources', async () => {
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('offline')))
  const cursor = encodeWorkFeedCursor({ offset: 0, pages: { sluhay: 'https://sluhay.com/page/2' } })
  for (const query of ['source=sluhay', 'cursor=' + cursor]) {
    const response = await get('work-feed?' + query)
    expect(response.status).toBe(502)
    expect(await response.json()).toMatchObject({ ok: false })
  }
})

it('keeps a working catalog when a second source fails', async () => {
  const pages = { sluhay: 'https://sluhay.com/', 'audiobook-mp3': 'https://audiobook-mp3.com/' }
  vi.stubGlobal('fetch', async (url: string) =>
    url === pages.sluhay ? new Response(null, { status: 503 }) : new Response(catalog))
  const response = await get('work-feed?cursor=' + encodeWorkFeedCursor({ offset: 0, pages }))
  expect(await response.json()).toMatchObject({ ok: true, data: { works: expect.arrayContaining([expect.anything()]) } })
})

it('loads the audiobook-mp3 playlist through the guarded book route', async () => {
  const fetchText = vi.fn().mockResolvedValueOnce(new Response(book)).mockResolvedValueOnce(new Response(playlist))
  vi.stubGlobal('fetch', fetchText)
  const response = await get('book?source=audiobook-mp3&url=https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv')
  expect(fetchText.mock.calls[1]?.[0]).toBe('https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/26720.pl.txt')
  expect(await response.json()).toMatchObject({ ok: true, data: { chapters: [
    { streamUrl: 'https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/track-0.mp3' }, expect.anything(),
  ] } })
})
