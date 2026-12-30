import { expect, it, vi } from 'vitest'
import type { Firestore } from 'firebase/firestore'
import { FirestoreProgressSyncStore } from './store'
import { ProgressSyncCodec } from './policy'

const readBack = vi.hoisted(() => vi.fn())
vi.mock('firebase/firestore', () => ({
  doc: vi.fn(), getDocFromServer: readBack, getDoc: vi.fn(), setDoc: vi.fn(), serverTimestamp: vi.fn(),
}))

it('acknowledges only the uploaded position and speed, even when another device saves during read-back', async () => {
  const store = new FirestoreProgressSyncStore({} as Firestore)
  const state = {
    editionId: 'book', chapterIndex: 1, positionSeconds: 30, preferredSpeed: null,
    isCompleted: false, updatedAtServerMs: 0,
  }
  const saved = { ...ProgressSyncCodec.toDocument('owner', state), updatedAt: { toMillis: () => 123 } }
  for (const change of [{ chapterIndex: 2 }, { preferredSpeed: 2 }, { uid: 'other' }]) {
    readBack.mockResolvedValueOnce({ data: () => ({ ...saved, ...change }) })
    expect(await store.push('owner', state)).toBeNull()
  }
  readBack.mockResolvedValueOnce({ data: () => saved })
  expect(await store.push('owner', state)).toBe(123)
})
