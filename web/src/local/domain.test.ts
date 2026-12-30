import { IDBFactory, IDBObjectStore } from 'fake-indexeddb'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mergeKeyFor } from '../sync/edition'
import { DomainStore, resolveRelationship, type WorkRelationshipRow } from './domain'
import { personIdentityOf } from './personIdentity'

function row(overrides: Partial<WorkRelationshipRow> & { mergeKey: string; state: WorkRelationshipRow['state'] }): WorkRelationshipRow {
  return {
    updatedAtServerMs: 100,
    updatedAtLocalMs: 100,
    title: 'Книга',
    author: 'Автор',
    ...overrides,
  }
}

beforeEach(() => {
  ;(globalThis as { indexedDB?: unknown }).indexedDB = new IDBFactory()
})

describe('resolveRelationship (LWW, tombstone ties — ADR-0034)', () => {
  it('newer server time wins', () => {
    const local = row({ mergeKey: 'k', state: 'entry', updatedAtServerMs: 100 })
    const incoming = row({ mergeKey: 'k', state: 'tombstone', updatedAtServerMs: 200 })
    expect(resolveRelationship(local, incoming).state).toBe('tombstone')
  })

  it('older incoming never resurrects a newer tombstone', () => {
    const local = row({ mergeKey: 'k', state: 'tombstone', updatedAtServerMs: 300 })
    const incoming = row({ mergeKey: 'k', state: 'entry', updatedAtServerMs: 200 })
    expect(resolveRelationship(local, incoming).state).toBe('tombstone')
  })

  it('a server-time tie goes to the tombstone', () => {
    const local = row({ mergeKey: 'k', state: 'entry', updatedAtServerMs: 100 })
    const incoming = row({ mergeKey: 'k', state: 'tombstone', updatedAtServerMs: 100 })
    expect(resolveRelationship(local, incoming).state).toBe('tombstone')
  })

  it('a tie between two entries resolves by local write time', () => {
    const local = row({ mergeKey: 'k', state: 'entry', updatedAtServerMs: 100, updatedAtLocalMs: 50 })
    const incoming = row({ mergeKey: 'k', state: 'entry', updatedAtServerMs: 100, updatedAtLocalMs: 60 })
    expect(resolveRelationship(local, incoming)).toBe(incoming)
  })
})

describe('DomainStore', () => {
  it.each([0, 100])('honors explicit removal and re-add after stamp %i without inventing a clock', async (stamp) => {
    const store = new DomainStore()
    const work = { title: 'Книга', author: 'Автор' }
    const { mergeKey } = await store.addLibraryEntry(work, stamp)
    expect(await store.tombstoneWork(mergeKey)).toMatchObject({ state: 'tombstone', updatedAtServerMs: stamp })
    expect(await store.addLibraryEntry(work)).toMatchObject({ state: 'entry', updatedAtServerMs: stamp })
    if (stamp > 0) {
      await store.applyRelationship(row({ mergeKey, state: 'tombstone', updatedAtServerMs: stamp }))
      expect(await store.libraryEntries()).toHaveLength(1)
    }
    await store.applyRelationship(row({ mergeKey, state: 'tombstone', updatedAtServerMs: stamp + 1 }))
    expect(await store.libraryEntries()).toEqual([])
  })

  it('rejects a failed relationship write and keeps the entry', async () => {
    const store = new DomainStore()
    const { mergeKey } = await store.addLibraryEntry({ title: 'Книга', author: 'Автор' })
    const write = vi.spyOn(IDBObjectStore.prototype, 'put').mockImplementationOnce(() => { throw new Error('quota') })
    try {
      await expect(store.tombstoneWork(mergeKey)).rejects.toThrow()
      expect(await store.libraryEntries()).toHaveLength(1)
    } finally {
      write.mockRestore()
    }
  })

  it('returns the original bookmark creation date after applying a newer remote edit', async () => {
    const store = new DomainStore(undefined, () => 10)
    const created = await store.addPersonBookmark({ role: 'author', personId: 'p', displayName: 'Автор' })
    const applied = await store.applyRemotePersonBookmark({ ...created, createdAt: 20, updatedAt: 21 })
    expect(applied.createdAt).toBe(10)
    expect(applied).toEqual(await store.personBookmarkOf('p'))
  })

  it('adds a library entry and reads it back through the relationship projection', async () => {
    const store = new DomainStore()
    await store.addLibraryEntry({ title: 'Книга', author: 'Автор' })
    const entries = await store.libraryEntries()
    expect(entries).toHaveLength(1)
    expect(entries[0]).toMatchObject({ title: 'Книга', author: 'Автор' })
  })

  it('tombstoning hides the Work from entries without erasing the Work row', async () => {
    const store = new DomainStore()
    await store.addLibraryEntry({ title: 'Книга', author: 'Автор' })
    const relationship = await store.relationshipOf((await store.libraryEntries())[0].mergeKey)
    await store.tombstoneWork(relationship!.mergeKey, 200)
    expect(await store.libraryEntries()).toEqual([])
    expect((await store.tombstones()).length).toBe(1)
  })

  it('a tombstone blocks a stale entry write from resurrecting the Work', async () => {
    const store = new DomainStore()
    await store.addLibraryEntry({ title: 'Книга', author: 'Автор' })
    const mergeKey = (await store.libraryEntries())[0].mergeKey
    await store.tombstoneWork(mergeKey, 200)
    // A delayed sync row (older server time) must not resurrect the Work.
    await store.applyRelationship(row({ mergeKey, state: 'entry', updatedAtServerMs: 100 }))
    expect(await store.libraryEntries()).toEqual([])
  })

  it('an explicitly newer entry action resurrects a previously hidden Work', async () => {
    const store = new DomainStore()
    const mergeKey = mergeKeyFor('Книга', 'Автор')
    await store.tombstoneWork(mergeKey, 100)
    await store.addLibraryEntry({ title: 'Книга', author: 'Автор' }, 200)
    expect((await store.libraryEntries()).length).toBe(1)
    expect((await store.tombstones()).length).toBe(0)
  })

  it('person bookmarks key by role and deterministic id, and remove cleanly', async () => {
    const store = new DomainStore()
    await store.addPersonBookmark({ role: 'narrator', personId: personIdentityOf('narrator', 'Читець').id, displayName: 'Читець' })
    await store.addPersonBookmark({ role: 'author', personId: personIdentityOf('author', 'Автор').id, displayName: 'Автор' })
    expect((await store.personBookmarks()).length).toBe(2)
    expect((await store.personBookmarks('narrator')).map((bookmark) => bookmark.personId)).toEqual([personIdentityOf('narrator', 'Читець').id])
    await store.removePersonBookmark(personIdentityOf('author', 'Автор').id)
    expect((await store.personBookmarks()).length).toBe(1)
  })

  it('degrades to empty reads when IndexedDB is unavailable', async () => {
    const store = new DomainStore(async () => null)
    expect(await store.libraryEntries()).toEqual([])
    expect(await store.tombstones()).toEqual([])
    expect(await store.personBookmarks()).toEqual([])
    expect(await store.relationshipOf('k')).toBeNull()
  })
})
