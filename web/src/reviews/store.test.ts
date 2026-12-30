import { describe, expect, it, vi } from 'vitest'
import type { Firestore } from 'firebase/firestore'
import { FirestoreReviewsStore } from './store'

const tx = vi.hoisted(() => ({ get: vi.fn(), set: vi.fn() }))
vi.mock('firebase/firestore', () => ({
  doc: vi.fn(),
  setDoc: tx.set,
  runTransaction: (_db: Firestore, run: (transaction: typeof tx) => Promise<boolean>) => run(tx),
}))

describe('review writes after an empty or failed list read', () => {
  const review = { workId: 'w', uid: 'a', authorName: 'A', rating: 4, body: 'original', createdAt: 100 }
  it.each([
    [{ ...review, body: 'new draft', createdAt: 200 }, false],
    [{ ...review, body: 'edit', editedAt: 200 }, true],
  ] as const)('only accepts an explicit edit of an existing document', async (draft, allowed) => {
    vi.clearAllMocks()
    tx.get.mockResolvedValueOnce({ exists: () => true, data: () => review })
    const store = new FirestoreReviewsStore({} as Firestore)
    expect(await store.putReview(draft)).toBe(allowed)
    expect(tx.set).toHaveBeenCalledTimes(allowed ? 1 : 0)
  })
})
