import { IDBFactory, IDBObjectStore } from 'fake-indexeddb'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { openListenerDatabase, type IdbDatabase } from './idb'

describe('listener IndexedDB writes', () => {
  let db: IdbDatabase

  beforeEach(async () => {
    globalThis.indexedDB = new IDBFactory()
    db = (await openListenerDatabase(1, [{ name: 'progress' }]))!
    await db.put('progress', 'original', 'book')
  })

  afterEach(() => {
    vi.restoreAllMocks()
    db.close()
  })

  it('reports committed writes and synchronous storage failures', async () => {
    expect(await db.put('progress', 'new', 'book')).toBe(true)
    expect(await db.delete('progress', 'book')).toBe(true)
    expect(await db.clear('progress')).toBe(true)
    db.close()
    expect(await db.put('progress', 'new', 'book')).toBe(false)
    expect(await db.delete('progress', 'book')).toBe(false)
    expect(await db.clear('progress')).toBe(false)
  })

  it.each(['put', 'delete', 'clear'] as const)('reports rollback after a successful %s request', async (method) => {
    const original = IDBObjectStore.prototype[method]
    vi.spyOn(IDBObjectStore.prototype, method).mockImplementationOnce(function (this: IDBObjectStore, ...args: unknown[]) {
      const request = Reflect.apply(original, this, args)
      request.addEventListener('success', () => this.transaction.abort())
      return request
    })
    const committed = await (method === 'put' ? db.put('progress', 'new', 'book')
      : method === 'delete' ? db.delete('progress', 'book') : db.clear('progress'))
    expect(committed).toBe(false)
    expect(await db.get('progress', 'book')).toBe('original')
  })
})
