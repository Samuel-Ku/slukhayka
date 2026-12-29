/**
 * #580 W0.2 — the small typed IndexedDB door for listener-owned data.
 *
 * R-W8: everything the listener cannot reconstruct (Listening State, and
 * later Library Entries, Tombstones, Person Bookmarks) lives in IndexedDB —
 * localStorage survives iOS Safari tab eviction only by luck and is capped
 * at ~5 MB everywhere. The wrapper is deliberately tiny: one open with a
 * declarative store list, versioned upgrades, one-request helpers. Every
 * failure degrades to `null`/`false` — never an exception (degrade-never,
 * the house rule of every local store).
 *
 * Tests inject `fake-indexeddb`; the browser uses the real `indexedDB`.
 */

export interface StoreSpec {
  name: string
  /** KeyPath options for `createObjectStore`; omit for out-of-line keys. */
  keyPath?: string | string[]
  /** Index specs created on every fresh store. */
  indexes?: Array<{ name: string; keyPath: string | string[] | Iterable<string> }>
}

interface IndexHint {
  name: string
  key: string | number
}

export interface IdbDatabase {
  get<T>(store: string, key: string | number): Promise<T | null>
  /** Without the hinted index this returns every row. Callers must still filter. */
  getAll<T>(store: string, hint?: IndexHint): Promise<T[]>
  /** Read and replace an inline-key record in one transaction. Returning the same row skips the write. */
  update<T>(store: string, key: string, change: (current: T | null) => T | null): Promise<T | null>
  add<T>(store: string, value: T): Promise<boolean>
  put<T>(store: string, value: T, key?: string | number): Promise<boolean>
  delete(store: string, key: string | number): Promise<boolean>
  clear(store: string): Promise<boolean>
  close(): void
}

function isSupported(): boolean {
  return typeof indexedDB !== 'undefined'
}

/** Opens (or upgrades) the database; resolves null when IDB is unavailable. */
export function openListenerDatabase(version = 1, stores: StoreSpec[] = []): Promise<IdbDatabase | null> {
  if (!isSupported()) return Promise.resolve(null)
  return new Promise((resolve) => {
    let request: IDBOpenDBRequest
    try {
      request = indexedDB.open('slukhayka-listener', version)
    } catch {
      resolve(null)
      return
    }
    request.onupgradeneeded = () => {
      const db = request.result
      for (const spec of stores) {
        const store = db.objectStoreNames.contains(spec.name)
          ? request.transaction!.objectStore(spec.name)
          : db.createObjectStore(spec.name, spec.keyPath !== undefined ? { keyPath: spec.keyPath } : undefined)
        for (const index of spec.indexes ?? []) {
          if (!store.indexNames.contains(index.name)) {
            store.createIndex(index.name, index.keyPath as string | string[])
          }
        }
      }
    }
    request.onsuccess = () => {
      const raw = request.result
      // A successful request can still be rolled back before the transaction commits.
      const write = (store: string, operation: (target: IDBObjectStore) => void): Promise<boolean> =>
        new Promise((done) => {
          try {
            const tx = raw.transaction(store, 'readwrite')
            tx.oncomplete = () => done(true)
            tx.onabort = () => done(false)
            operation(tx.objectStore(store))
          } catch {
            done(false)
          }
        })
      resolve({
        get<T>(store: string, key: string | number): Promise<T | null> {
          return new Promise((done) => {
            try {
              const r = raw.transaction(store, 'readonly').objectStore(store).get(key)
              r.onsuccess = () => done((r.result as T | undefined) ?? null)
              r.onerror = () => done(null)
            } catch {
              done(null)
            }
          })
        },
        getAll<T>(store: string, hint?: IndexHint): Promise<T[]> {
          return new Promise((done) => {
            try {
              const source = raw.transaction(store, 'readonly').objectStore(store)
              const r = hint && source.indexNames.contains(hint.name)
                ? source.index(hint.name).getAll(hint.key)
                : source.getAll()
              r.onsuccess = () => done((r.result as T[]) ?? [])
              r.onerror = () => done([])
            } catch {
              done([])
            }
          })
        },
        async update<T>(store: string, key: string, change: (current: T | null) => T | null): Promise<T | null> {
          let result: T | null = null
          const committed = await write(store, (target) => {
            const read = target.get(key)
            read.onsuccess = () => {
              try {
                const current = (read.result as T | undefined) ?? null
                result = change(current)
                if (result !== null && result !== current) target.put(result)
              } catch {
                target.transaction.abort()
              }
            }
          })
          return committed ? result : null
        },
        add: (store, value) => write(store, (target) => target.add(value)),
        put: (store, value, key) => write(store, (target) =>
          key === undefined ? target.put(value) : target.put(value, key)),
        delete: (store, key) => write(store, (target) => target.delete(key)),
        clear: (store) => write(store, (target) => target.clear()),
        close(): void {
          raw.close()
        },
      })
    }
    request.onerror = () => resolve(null)
    request.onblocked = () => resolve(null)
  })
}
