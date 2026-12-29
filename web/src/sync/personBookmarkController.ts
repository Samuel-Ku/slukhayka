import type { DomainStore, PersonBookmarkEntity, PersonRole } from '../local/domain'
import type { PersonBookmarkSyncStore } from './personBookmarkStore'
import {
  pendingDeleteKey,
  remoteWins,
  shouldPush,
  toDomainBookmark,
  wireKindOf,
  type RemotePersonBookmark,
} from './personBookmarkSync'

/**
 * #582 W0.4 — the web orchestrator of person-bookmark sync, sequenced
 * exactly like Android's `PersonBookmarksSyncController` (#404) and gated
 * exactly like the web's `WorkRelationshipController` (same gates, same
 * degrade-never):
 *
 *  - `toggle` — the UI's one action: add → local write + upload;
 *    remove → the pending-delete marker is persisted FIRST (an offline
 *    removal must not be resurrected by a later pull), then the remote
 *    doc is deleted and the marker dropped on success.
 *  - `sync` — pull every cloud row, apply the strictly-newer ones through
 *    the domain's LWW projection, push local rows whose clock is ahead,
 *    and flush queued removals. Pull never infers deletion.
 *  - `mergeAtLinking` — after a Recovery-Code restore, pre-link local
 *    rows upload (the account has no doc for them) and the account's
 *    rows apply through the same LWW rule.
 *
 * A null store (no Firebase config) or an unbound (`local-…`) profile
 * makes every entry point a no-op — and refusing sync NEVER deletes local
 * bookmarks: `remove` touches only the cloud row.
 */
export class PersonBookmarkSyncController {
  private uidOverride: { uid: string | null; previous: string | null } | null = null

  constructor(
    private readonly getUid: () => string | null,
    private readonly domain: DomainStore,
    private readonly store: PersonBookmarkSyncStore | null,
    private readonly isEnabled: () => boolean,
    private readonly pendingDeletes: PendingPersonBookmarkDeletes,
  ) {}

  /** After a Recovery-Code restore the binding is newer than the injected getter's view. */
  setUid(uid: string | null): void {
    this.uidOverride = { uid, previous: this.getUid() }
  }

  private boundUid(): string | null {
    const current = this.getUid()
    // The override only bridges the render between restore and the new profile.
    if (this.uidOverride !== null && current !== this.uidOverride.previous) this.uidOverride = null
    const uid = this.uidOverride === null ? current : this.uidOverride.uid
    if (uid === null || uid.startsWith('local-')) return null
    return uid
  }

  private gate(): string | null {
    if (!this.isEnabled()) return null
    if (this.store === null) return null
    return this.boundUid()
  }

  /** The UI's ONE toggle: bookmark on, bookmark off (Android's toggle). */
  async toggle(role: PersonRole, displayName: string): Promise<boolean> {
    const uid = this.gate()
    const { personIdentityOf } = await import('../local/personIdentity')
    const identity = personIdentityOf(role, displayName)
    const existing = await this.domain.personBookmarkOf(identity.id)
    if (existing !== null) {
      await this.removeBookmark(uid, existing)
      return false
    }
    await this.domain.addPersonBookmark({ role, personId: identity.id, displayName: identity.displayName })
    const bookmark = await this.domain.personBookmarkOf(identity.id)
    if (bookmark !== null && uid !== null && this.gate() === uid) {
      this.pendingDeletes.remove(uid, wireKindOf(role), identity.id)
      await this.push(uid, bookmark)
    }
    return true
  }

  /** Local-first removal: the marker persists BEFORE the network call. */
  async remove(personId: string): Promise<void> {
    const uid = this.gate()
    const bookmark = await this.domain.personBookmarkOf(personId)
    if (bookmark !== null) await this.removeBookmark(uid, bookmark)
  }

  private async removeBookmark(uid: string | null, bookmark: PersonBookmarkEntity): Promise<void> {
    await this.domain.removePersonBookmark(bookmark.personId)
    if (uid === null || this.gate() !== uid) return
    const kind = wireKindOf(bookmark.role)
    this.pendingDeletes.add(uid, kind, bookmark.personId)
    await this.flushPendingDelete(uid, kind, bookmark.personId)
  }

  private async push(uid: string, bookmark: PersonBookmarkEntity): Promise<void> {
    if (this.store === null || this.gate() !== uid) return
    await this.store.push(uid, bookmark).catch(() => null)
  }

  /** The full sync pass — Android's sequence, gated. */
  async sync(): Promise<void> {
    const uid = this.gate()
    if (uid === null || this.store === null) return
    await this.runPass(uid)
  }

  /**
   * The linking moment (Recovery-Code restore): the SAME Android pass over
   * the freshly-bound account — pre-link local rows upload when the account
   * has no doc for them (or an older one), and every account row applies
   * through the LWW rule, including rows the browser never touched.
   */
  async mergeAtLinking(): Promise<{ uploaded: number; applied: number }> {
    const uid = this.gate()
    if (uid === null || this.store === null) return { uploaded: 0, applied: 0 }
    return this.runPass(uid)
  }

  /** Android's PersonBookmarksSyncController.sync() — one honest pass. */
  private async runPass(uid: string): Promise<{ uploaded: number; applied: number }> {
    const store = this.store
    if (store === null) return { uploaded: 0, applied: 0 }
    // 1. Flush queued removals first: a deleted doc must not re-pull.
    const pending = this.pendingDeletes.keys(uid)
    const deletedKeys = new Set(pending.map(([kind, personId]) => pendingDeleteKey(kind, personId)))
    for (const [kind, personId] of pending) {
      await this.flushPendingDelete(uid, kind, personId)
    }
    let applied = 0
    let uploaded = 0
    if (this.gate() !== uid) return { uploaded, applied }
    // 2. Pull, filter pending deletes, apply strictly-newer remote rows.
    const remoteRows = await store.pullAll(uid).catch(() => null)
    if (remoteRows === null || this.gate() !== uid) return { uploaded, applied }
    for (const [kind, personId] of this.pendingDeletes.keys(uid)) {
      deletedKeys.add(pendingDeleteKey(kind, personId))
    }
    const remoteByKey = new Map<string, RemotePersonBookmark>()
    for (const row of remoteRows) {
      if (deletedKeys.has(pendingDeleteKey(row.kind, row.personId))) continue
      remoteByKey.set(pendingDeleteKey(row.kind, row.personId), row)
      const local = await this.domain.personBookmarkOf(row.personId)
      if (this.gate() !== uid) return { uploaded, applied }
      if (remoteWins(local, row)) {
        await this.domain.applyRemotePersonBookmark(toDomainBookmark(row))
        applied++
      }
    }
    // 3. Local rows whose clock is ahead push (the phone's newer row won).
    for (const bookmark of await this.domain.personBookmarks()) {
      if (this.gate() !== uid) break
      const key = pendingDeleteKey(wireKindOf(bookmark.role), bookmark.personId)
      if (deletedKeys.has(key)) continue
      const remote = remoteByKey.get(key) ?? null
      if (shouldPush(bookmark, remote)) {
        await this.push(uid, bookmark)
        uploaded++
      }
    }
    return { uploaded, applied }
  }

  private async flushPendingDelete(uid: string, kind: string, personId: string): Promise<void> {
    if (this.store === null || this.gate() !== uid) return
    const ok = await this.store.remove(uid, kind, personId).catch(() => false)
    if (ok) this.pendingDeletes.remove(uid, kind, personId)
  }
}

/** Android's PendingPersonBookmarkDeletes — persist before the network call. */
export interface PendingPersonBookmarkDeletes {
  keys(uid: string): Array<[string, string]>
  add(uid: string, kind: string, personId: string): void
  remove(uid: string, kind: string, personId: string): void
}

/** localStorage-backed marker list, same shape as Android's SharedPreferences impl. */
export class LocalPendingPersonBookmarkDeletes implements PendingPersonBookmarkDeletes {
  private static readonly KEY = 'slukhayka.pending_person_bookmark_deletes'
  private readonly cache = new Map<string, Array<[string, string]>>()

  constructor(private readonly storage: { getItem(key: string): string | null; setItem(key: string, value: string): void }) {}

  // Old unscoped markers cannot be attributed safely. Never replay them.
  private key(uid: string): string {
    return `${LocalPendingPersonBookmarkDeletes.KEY}:${uid}`
  }

  private load(uid: string): Array<[string, string]> {
    const cached = this.cache.get(uid)
    if (cached !== undefined) return cached
    let entries: Array<[string, string]>
    try {
      const raw = this.storage.getItem(this.key(uid))
      const parsed = raw === null ? [] : (JSON.parse(raw) as unknown)
      entries = Array.isArray(parsed)
        ? parsed.filter((entry): entry is [string, string] =>
            Array.isArray(entry) && entry.length === 2 && typeof entry[0] === 'string' && typeof entry[1] === 'string')
        : []
    } catch {
      entries = []
    }
    this.cache.set(uid, entries)
    return entries
  }

  private persist(uid: string): void {
    try {
      this.storage.setItem(this.key(uid), JSON.stringify(this.load(uid)))
    } catch {
      // degrade-never: the in-memory list still applies this session
    }
  }

  keys(uid: string): Array<[string, string]> {
    return [...this.load(uid)]
  }

  add(uid: string, kind: string, personId: string): void {
    const list = this.load(uid)
    if (!list.some(([k, id]) => k === kind && id === personId)) list.push([kind, personId])
    this.persist(uid)
  }

  remove(uid: string, kind: string, personId: string): void {
    const entries = this.load(uid)
    const index = entries.findIndex(([k, id]) => k === kind && id === personId)
    if (index === -1) return
    entries.splice(index, 1)
    this.persist(uid)
  }
}