import { describe, expect, it, vi } from 'vitest'
import { Timestamp, type Firestore } from 'firebase/firestore'
import { FirestorePersonBookmarkStore } from './personBookmarkStore'

const read = vi.hoisted(() => vi.fn())
vi.mock('firebase/firestore', async (importOriginal) => ({
  ...await importOriginal<typeof import('firebase/firestore')>(),
  collection: vi.fn(),
  query: vi.fn(),
  where: vi.fn(),
  getDocsFromServer: read,
}))

describe('Firestore person bookmark reads', () => {
  const store = new FirestorePersonBookmarkStore({} as Firestore)
  const bookmark = { kind: 'AUTHOR', personId: 'p', displayName: 'Автор', notifyEnabled: true }

  it.each([Timestamp.fromMillis(500), 500])('decodes the cloud clock %s', async (updatedAt) => {
    read.mockResolvedValueOnce({ docs: [{ data: () => ({ uid: 'a', ...bookmark, updatedAt }) }] })
    expect(await store.pullAll('a')).toEqual([{ ...bookmark, updatedAtServerMs: 500 }])
  })

  it('distinguishes an unavailable or unreadable account from an empty account', async () => {
    read.mockRejectedValueOnce(new Error('offline'))
    expect(await store.pullAll('a')).toBeNull()
    read.mockResolvedValueOnce({ docs: [{ data: () => ({ uid: 'a', ...bookmark, updatedAt: null }) }] })
    expect(await store.pullAll('a')).toBeNull()
    read.mockResolvedValueOnce({ docs: [] })
    expect(await store.pullAll('a')).toEqual([])
  })
})
