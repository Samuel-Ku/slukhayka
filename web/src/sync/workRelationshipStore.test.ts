import { describe, expect, it, vi } from 'vitest'
import type { Firestore } from 'firebase/firestore'
import { IDBFactory } from 'fake-indexeddb'
import { DomainStore } from '../local/domain'
import { WorkRelationshipController } from './workRelationshipController'
import { FirestoreWorkRelationshipStore, InMemoryWorkRelationshipStore } from './workRelationshipStore'
import { WorkRelationshipCodec, documentIdForRelationship } from './workRelationships'
import type { RemoteWorkRelationship } from './workRelationships'

function row(mergeKey: string, state: RemoteWorkRelationship['state'], serverMs: number): RemoteWorkRelationship {
  return { mergeKey, state, title: 'Книга', author: 'Автор', updatedAtServerMs: serverMs }
}

describe('InMemoryWorkRelationshipStore', () => {
  it('push writes the codec document, returns the server stamp; the doc never carries a client clock', async () => {
    const store = new InMemoryWorkRelationshipStore()
    const stamp = await store.push('u1', row('k', 'entry', 0))
    expect(stamp).not.toBeNull()
    expect(stamp!).toBeGreaterThan(0)
    const doc = store.documents.get(documentIdForRelationship('u1', 'k'))!
    expect(doc[WorkRelationshipCodec.FIELD_STATE]).toBe('entry')
    expect(doc[WorkRelationshipCodec.FIELD_UPDATED_AT]).toBe(stamp)
  })

  it('pull decodes the stored document and misses honestly when absent', async () => {
    const store = new InMemoryWorkRelationshipStore()
    expect(await store.pull('u1', 'k')).toBeNull()
    await store.push('u1', row('k', 'tombstone', 0))
    expect((await store.pull('u1', 'k'))?.state).toBe('tombstone')
  })

  it('pullAll reads only the listener\u2019s own rows (uid-prefixed key space)', async () => {
    const store = new InMemoryWorkRelationshipStore()
    await store.push('u1', row('k1', 'entry', 0))
    await store.push('u1', row('k2', 'tombstone', 0))
    await store.push('u2', row('k3', 'entry', 0))
    const own = await store.pullAll('u1')
    expect(own.map((r) => r.mergeKey).sort()).toEqual(['k1', 'k2'])
  })

  it('a closed-shape document with an unknown extra field fails closed on pull', async () => {
    const store = new InMemoryWorkRelationshipStore()
    const id = documentIdForRelationship('u1', 'k')
    store.documents.set(id, {
      ...WorkRelationshipCodec.toDocument('u1', row('k', 'entry', 5)),
      updatedAt: 5,
      rogue: true,
    })
    expect(await store.pull('u1', 'k')).toBeNull()
  })
})

const transaction = vi.hoisted(() => ({ get: vi.fn(), set: vi.fn(), list: vi.fn(), readBack: vi.fn(), write: vi.fn() }))
vi.mock('firebase/firestore', async (importOriginal) => ({
  ...await importOriginal<typeof import('firebase/firestore')>(),
  doc: vi.fn(),
  collection: vi.fn(),
  where: vi.fn(),
  query: vi.fn(),
  getDocs: transaction.list,
  setDoc: transaction.write,
  getDocFromServer: transaction.readBack,
  runTransaction: (_db: unknown, run: (tx: typeof transaction) => Promise<boolean>) => run(transaction),
}))

describe('Firestore linking transaction', () => {
  it.each(['failed', 'revoked', 'existing', 'missing'])('creates only after a confirmed miss (%s)', async (mode) => {
    vi.clearAllMocks()
    globalThis.indexedDB = new IDBFactory()
    const domain = new DomainStore()
    const store = new FirestoreWorkRelationshipStore({} as Firestore)
    let enabled = true
    const controller = new WorkRelationshipController(() => 'a', domain, store, () => enabled)
    await domain.tombstoneWork('key')
    transaction.get.mockImplementationOnce(async () => {
      if (mode === 'failed') throw new Error('offline')
      if (mode === 'revoked') enabled = false
      return { exists: () => mode === 'existing' }
    })
    transaction.list.mockResolvedValueOnce({ forEach: () => {} })
    const { uploaded } = await controller.mergeAtLinking()
    expect(transaction.get).toHaveBeenCalledTimes(1)
    expect(transaction.set).toHaveBeenCalledTimes(mode === 'missing' ? 1 : 0)
    expect(uploaded).toBe(mode === 'missing' ? 1 : 0)
    expect(transaction.list).toHaveBeenCalledTimes(mode === 'revoked' ? 0 : 1)
  })
})

describe('Firestore relationship acknowledgement', () => {
  it.each([
    [{}, 800],
    [{ state: 'tombstone' }, null],
    [{ uid: 'other' }, null],
    [{ mergeKey: 'other' }, null],
    [{ title: 'Another title' }, null],
    [{ author: 'Another author' }, null],
  ] as const)('checks the complete server projection against the write (%o)', async (changes, expected) => {
    const store = new FirestoreWorkRelationshipStore({} as Firestore)
    const sent = row('work', 'entry', 0)
    transaction.readBack.mockResolvedValueOnce({
      data: () => ({ ...WorkRelationshipCodec.toDocument('a', sent), updatedAt: { toMillis: () => 800 }, ...changes }),
    })
    expect(await store.push('a', sent)).toBe(expected)
  })
})
