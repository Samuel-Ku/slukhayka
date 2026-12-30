/**
 * #580 W0.2 — the hybrid facade that lets the existing synchronous engine
 * keep its `StorageLike` shape while the data actually lives in IndexedDB
 * (R-W8, «доступ через наявні StorageLike-подібні інтерфейси»).
 *
 * Boot gate: `main.tsx` awaits `whenBooted()` before the first render, so
 * listeners never see a half-hydrated screen. Reads before the gate are
 * honest misses; writes before the gate are buffered in memory and replayed
 * over the hydrated data at boot (a pre-boot write is the freshest fact the
 * app knows — it must not be lost to a StrictMode double-effect race).
 *
 * localStorage keeps only small settings and the migration/heartbeat
 * markers; the `slukhayka.listening.*` rows migrate into IndexedDB on the
 * first boot and never return.
 */
import {
  bootListenerStorage,
  collectLegacyListeningRows,
  requestPersistentStorage,
  type BootOutcome,
  type ListenerDatabase,
  type MigrationStorage,
} from './listeningState'
import { listeningStateKey, parseSnapshotValue, type LocalListeningStateSnapshot, type StorageLike } from '../player/localState'

/** The canonical key the synchronous facade answers on. */
export function listeningStateKeyFor(editionId: string): string {
  return listeningStateKey(editionId)
}

/** Maps a listening key back to its Edition id; other keys return null. */
export function editionIdFromListeningKey(key: string): string | null {
  const prefix = 'slukhayka.listening.'
  if (!key.startsWith(prefix)) return null
  const editionId = key.slice(prefix.length)
  return editionId === '' ? null : editionId
}

export class HybridListeningStateStorage implements StorageLike {
  private memory = new Map<string, string>()
  private booted: Promise<BootOutcome> | null = null
  private hydrated = false
  private pending = new Map<string, LocalListeningStateSnapshot | null>()
  private resetPending = false
  private writes = Promise.resolve(true)

  constructor(
    private readonly store: ListenerDatabase,
    private readonly storage: MigrationStorage,
    private readonly now: () => number = () => Date.now(),
  ) {}

  /** Awaits boot (persistence request + migration + hydration). Idempotent — every caller shares one run. */
  whenBooted(): Promise<BootOutcome> {
    if (this.booted === null) {
      this.booted = requestPersistentStorage()
        .catch(() => false)
        .then(() =>
          bootListenerStorage({
            store: this.store,
            storage: this.storage,
            now: this.now,
          }),
        )
        .then((outcome) => {
          const snapshots = new Map<string, LocalListeningStateSnapshot>()
          if (this.resetPending) {
            this.enqueue(() => this.store.clearAllSnapshots())
          } else {
            for (const snapshot of outcome.snapshots) {
              if (this.pending.has(snapshot.editionId)) continue
              snapshots.set(snapshot.editionId, snapshot)
              this.memory.set(listeningStateKeyFor(snapshot.editionId), JSON.stringify(snapshot))
            }
          }
          for (const [editionId, snapshot] of this.pending) {
            if (snapshot === null) this.enqueue(() => this.store.clearSnapshot(editionId))
            else {
              snapshots.set(editionId, snapshot)
              this.enqueue(() => this.store.saveSnapshot(snapshot))
            }
          }
          this.pending.clear()
          this.hydrated = true
          return { ...outcome, snapshots: [...snapshots.values()] }
        })
    }
    return this.booted
  }

  private enqueue(operation: () => Promise<boolean | void>): Promise<boolean> {
    const current = this.writes.then(operation).then((result) => result !== false, () => false)
    this.writes = Promise.all([this.writes, current]).then(([prior, committed]) => prior && committed)
    return current
  }

  /** False if any save, delete or reset since the previous flush failed to commit. */
  async flushWrites(): Promise<boolean> {
    await this.whenBooted()
    let last: Promise<boolean>
    let committed: boolean
    do {
      last = this.writes
      committed = await last
    } while (last !== this.writes)
    this.writes = Promise.resolve(true)
    return committed
  }

  getItem(key: string): string | null {
    return this.memory.get(key) ?? null
  }

  setItem(key: string, value: string): void {
    this.memory.set(key, value)
    const editionId = editionIdFromListeningKey(key)
    if (editionId === null) return
    let snapshot: LocalListeningStateSnapshot | null
    try {
      snapshot = parseSnapshotValue(JSON.parse(value))
    } catch {
      return
    }
    if (snapshot === null || snapshot.editionId !== editionId) return
    if (!this.hydrated) this.pending.set(editionId, snapshot)
    else this.enqueue(() => this.store.saveSnapshot(snapshot))
  }

  removeItem(key: string): void {
    const editionId = editionIdFromListeningKey(key)
    if (editionId !== null) void this.clearSnapshot(editionId)
    else this.memory.delete(key)
  }

  async clearSnapshot(editionId: string): Promise<boolean> {
    const key = listeningStateKeyFor(editionId)
    this.memory.delete(key)
    // An unconfirmed legacy copy must not restore a position the listener cleared.
    try {
      this.storage.removeItem(key)
    } catch {
      // A revoked localStorage permission must not block the IndexedDB reset.
    }
    if (!this.hydrated) {
      this.pending.set(editionId, null)
      return this.flushWrites()
    }
    return this.enqueue(() => this.store.clearSnapshot(editionId))
  }

  /**
   * #591 W5.2 — «Скинути позиції прослуховування»: the exact scope of one
   * honest clear. The memory mirror, the pre-boot buffer AND the IndexedDB
   * rows all go — the engine's next save starts a fresh book. Settings,
   * bookmarks, library rows and preferences are untouched (they live in
   * other stores). Degrade-never: an IDB failure still empties the
   * synchronous view, so the UI never claims a reset that did not happen.
   */
  async clearListeningSnapshots(): Promise<boolean> {
    for (const key of Array.from(this.memory.keys())) {
      if (editionIdFromListeningKey(key) !== null) this.memory.delete(key)
    }
    this.pending.clear()
    try {
      for (const row of collectLegacyListeningRows(this.storage)) this.storage.removeItem(row.key)
    } catch {
      // IndexedDB may still be available after localStorage access is revoked.
    }
    if (!this.hydrated) {
      this.resetPending = true
      return this.flushWrites()
    }
    return this.enqueue(() => this.store.clearAllSnapshots())
  }
}
