// @vitest-environment jsdom
/**
 * #591 W5.2 — the Сховище and Приватність directions:
 * - storage shows honest usage rows, keeps the destructive actions in a
 *   separated danger zone, and every clear carries Android's exact-scope
 *   confirmation (question + consequence) with a destructive confirm;
 * - privacy is honest TEXT about the real transport (ADR-0024 п.4) — no
 *   dead toggles.
 */
import 'fake-indexeddb/auto'
import { IDBFactory } from 'fake-indexeddb'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { Settings } from './Settings'
import { ClearConfirmation } from './settingsDirections'
import { IdbListeningStateStore } from '../local/listeningState'
import { HybridListeningStateStorage } from '../local/hybridListeningState'
import { DomainStore } from '../local/domain'
import { RecommendationPrefsStore } from '../local/recommendationPrefs'
import { RecommendationParticipation } from '../recommend/participation'
import { AUDIO_CACHE_NAME } from '../offline/policy'
import { setUiLocale } from '../i18n/locale'
import type { ManagementCache, ManagementCacheStorage } from '../local/storageManagement'

class FakeCache implements ManagementCache {
  private entries = new Map<string, Response>()

  async matchAll(): Promise<readonly Response[]> {
    return Array.from(this.entries.values())
  }

  async keys(): Promise<readonly (Request | string)[]> {
    return Array.from(this.entries.keys())
  }

  async delete(request: RequestInfo | string): Promise<boolean> {
    return this.entries.delete(String(request))
  }

  put(key: string, response: Response): void {
    this.entries.set(key, response)
  }

  clearAll(): void {
    this.entries.clear()
  }
}

function cacheStorageWith(cache: FakeCache): ManagementCacheStorage {
  return {
    open: vi.fn(async () => cache),
    // The real CacheStorage.delete removes the whole cache — the fake must
    // actually drop the entries, or the post-clear measure would lie.
    delete: vi.fn(async (name: string) => {
      if (name !== AUDIO_CACHE_NAME) return false
      cache.clearAll()
      return true
    }),
  }
}

const localProfile = { uid: 'local-abc123', nickname: 'Слухач-1' }

beforeEach(() => {
  globalThis.indexedDB = new IDBFactory()
  setUiLocale('uk')
  window.localStorage.clear()
})

afterEach(() => {
  cleanup()
})

describe('Сховище direction', () => {
  it('opens from the settings row, shows honest usage rows and the separated danger zone', async () => {
    const user = userEvent.setup()
    const idb = new IdbListeningStateStore()
    await idb.saveSnapshot({ editionId: 'e1', chapterIndex: 0, positionSeconds: 10, isCompleted: false, preferredSpeed: null, lastPausedAtEpochMs: null })
    const cache = new FakeCache()
    cache.put('relay-1', new Response(new Uint8Array(2048), { status: 200 }))
    render(
      <Settings
        profile={localProfile}
        recommendationPrefs={new RecommendationPrefsStore()}
        domainStore={new DomainStore()}
        participation={new RecommendationParticipation(window.localStorage)}
        hybrid={new HybridListeningStateStorage(idb, window.localStorage)}
        idbStore={idb}
        storage={window.localStorage}
        cacheStorage={cacheStorageWith(cache)}
      />,
    )
    await user.click(screen.getByRole('button', { name: /Сховище/ }))
    expect(screen.getByRole('heading', { level: 1, name: 'Сховище' })).toBeTruthy()
    // Neutral usage rows: the snapshot count comes from the real store.
    await waitFor(() => expect(screen.getByText('Позиції прослуховування')).toBeTruthy())
    expect(await screen.findByText('1')).toBeTruthy()
    expect(screen.getByText('2 КБ')).toBeTruthy() // the audio cache's real bytes
    // The danger zone is separated (ADR-0014) and destructive-styled.
    expect(screen.getByRole('heading', { name: 'Небезпечна зона' })).toBeTruthy()
    expect(screen.getByRole('button', { name: 'Очистити кеш аудіо' })).toBeTruthy()
    expect(screen.getByRole('button', { name: 'Скинути позиції прослуховування' })).toBeTruthy()
  })

  // #1790 (slk-20261129-ae6631): a byte size is a chrome string, so the EN
  // locale renders it with English units — and nothing on the screen or in the
  // clear-audio confirmation may fall back to Cyrillic.
  it('renders byte sizes in English under the en locale (#1790)', async () => {
    setUiLocale('en')
    const user = userEvent.setup()
    const cache = new FakeCache()
    cache.put('relay-1', new Response(new Uint8Array(2048), { status: 200 }))
    render(
      <Settings
        profile={localProfile}
        recommendationPrefs={new RecommendationPrefsStore()}
        domainStore={new DomainStore()}
        participation={new RecommendationParticipation(window.localStorage)}
        hybrid={new HybridListeningStateStorage(new IdbListeningStateStore(), window.localStorage)}
        idbStore={new IdbListeningStateStore()}
        storage={window.localStorage}
        cacheStorage={cacheStorageWith(cache)}
      />,
    )
    await user.click(screen.getByRole('button', { name: /Storage/ }))
    await waitFor(() => expect(screen.getByText('Audio cache')).toBeTruthy())
    expect(await screen.findByText('2 KB')).toBeTruthy() // the audio cache's real bytes, in EN

    // AC-4: the storage card and its destructive confirmation are Cyrillic-free
    // in EN — the greeting/profile card is out of scope for this guard.
    const cyrillic = /[А-Яа-яІіЇїЄєҐґ]/
    const card = screen.getByText('Usage').closest('.profile-card')
    expect(card).not.toBeNull()
    expect(card!.textContent ?? '').not.toMatch(cyrillic)
    await user.click(screen.getByRole('button', { name: 'Clear the audio cache' }))
    const dialog = await screen.findByRole('alertdialog')
    expect(dialog.textContent ?? '').not.toMatch(cyrillic)
  })

  it('clears the audio cache with the exact-scope confirmation', async () => {
    const user = userEvent.setup()
    const cache = new FakeCache()
    cache.put('relay-1', new Response(new Uint8Array(2048), { status: 200 }))
    const storage = cacheStorageWith(cache)
    const idb = new IdbListeningStateStore()
    render(
      <Settings
        profile={localProfile}
        recommendationPrefs={new RecommendationPrefsStore()}
        domainStore={new DomainStore()}
        participation={new RecommendationParticipation(window.localStorage)}
        hybrid={new HybridListeningStateStorage(idb, window.localStorage)}
        idbStore={idb}
        storage={window.localStorage}
        cacheStorage={storage}
      />,
    )
    await user.click(screen.getByRole('button', { name: /Сховище/ }))
    await user.click(await screen.findByRole('button', { name: 'Очистити кеш аудіо' }))

    const dialog = await screen.findByRole('alertdialog')
    expect(dialog.textContent).toContain('Очистити кеш аудіо?')
    expect(dialog.textContent).toContain('Нещодавно слухані розділи зникнуть з офлайн-доступу')
    await user.click(screen.getByRole('button', { name: 'Очистити' }))

    expect(storage.delete).toHaveBeenCalledWith(AUDIO_CACHE_NAME)
    expect(await screen.findByText('Кеш аудіо очищено')).toBeTruthy()
    expect(await screen.findByText('Кешу аудіо немає')).toBeTruthy()
  })

  it('resets listening positions with the exact-scope confirmation', async () => {
    const user = userEvent.setup()
    const idb = new IdbListeningStateStore()
    await idb.saveSnapshot({ editionId: 'e1', chapterIndex: 3, positionSeconds: 500, isCompleted: false, preferredSpeed: null, lastPausedAtEpochMs: null })
    const hybrid = new HybridListeningStateStorage(idb, window.localStorage)
    await hybrid.whenBooted() // the app boots before render — so does the test
    render(
      <Settings
        profile={localProfile}
        recommendationPrefs={new RecommendationPrefsStore()}
        domainStore={new DomainStore()}
        participation={new RecommendationParticipation(window.localStorage)}
        hybrid={hybrid}
        idbStore={idb}
        storage={window.localStorage}
        cacheStorage={null}
      />,
    )
    await user.click(screen.getByRole('button', { name: /Сховище/ }))
    await waitFor(() => expect(screen.getByText('Позиції прослуховування')).toBeTruthy())

    await user.click(screen.getByRole('button', { name: 'Скинути позиції прослуховування' }))
    const dialog = await screen.findByRole('alertdialog')
    expect(dialog.textContent).toContain('Скинути позиції прослуховування?')
    expect(dialog.textContent).toContain('Кожна книга почнеться з початку')
    expect(dialog.textContent).toContain('Закладки та бібліотека залишаться')
    await user.click(screen.getByRole('button', { name: 'Скинути' }))

    expect(await screen.findByText('Позиції скинуто')).toBeTruthy()
    expect(await idb.allSnapshots()).toHaveLength(0)
    expect(await screen.findByText('0')).toBeTruthy()
  })
})

describe('Приватність direction', () => {
  it('explains the real transport honestly — no dead toggles', async () => {
    const user = userEvent.setup()
    render(
      <Settings
        profile={localProfile}
        recommendationPrefs={new RecommendationPrefsStore()}
        domainStore={new DomainStore()}
        participation={new RecommendationParticipation(window.localStorage)}
        hybrid={new HybridListeningStateStorage(new IdbListeningStateStore(), window.localStorage)}
        idbStore={new IdbListeningStateStore()}
        storage={window.localStorage}
        cacheStorage={null}
      />,
    )
    await user.click(screen.getByRole('button', { name: /Приватність/ }))
    expect(screen.getByRole('heading', { level: 1, name: 'Приватність' })).toBeTruthy()
    expect(screen.getByText('Сторінки джерел')).toBeTruthy()
    expect(screen.getByText(/воркер застосунку/)).toBeTruthy()
    expect(screen.getByText('Аудіо')).toBeTruthy()
    expect(screen.getByText(/напряму з джерела/)).toBeTruthy()
    expect(screen.getByText('Приватний маршрут')).toBeTruthy()
    expect(screen.getByText(/Проксі чи Tor на web немає/)).toBeTruthy()
    // No dead switches anywhere on the screen.
    expect(screen.queryByRole('checkbox')).toBeNull()
    expect(screen.queryByRole('switch')).toBeNull()
  })
})
/**
 * #1841 (slk-20261129-f87f77) — the exact-scope destructive confirmation is a
 * modal alertdialog: Tab/Shift+Tab stay inside, Escape cancels it and never
 * confirms. While the action is in flight (D5) Escape is ignored, so the
 * sheet cannot vanish and no second action starts.
 */
describe('the destructive confirmation is a keyboard-contained modal', () => {
  function renderConfirmation(working = false) {
    const onConfirm = vi.fn()
    const onDismiss = vi.fn()
    render(
      <ClearConfirmation
        title="Очистити кеш аудіо?"
        consequence="Нещодавно слухані розділи зникнуть з офлайн-доступу."
        confirmLabel="Очистити"
        working={working}
        onConfirm={onConfirm}
        onDismiss={onDismiss}
      />
    )
    return {
      dialog: screen.getByRole('alertdialog'),
      onConfirm,
      onDismiss,
    }
  }

  it('AC-1: wraps Tab and Shift+Tab inside the alertdialog', () => {
    const { dialog } = renderConfirmation()
    const controls = Array.from(
      dialog.querySelectorAll<HTMLElement>(
        'button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])'
      )
    ).filter((element) => !element.hasAttribute('disabled'))
    const first = controls[0]
    const last = controls[controls.length - 1]

    last.focus()
    fireEvent.keyDown(document, { key: 'Tab' })
    expect(document.activeElement).toBe(first)
    first.focus()
    fireEvent.keyDown(document, { key: 'Tab', shiftKey: true })
    expect(document.activeElement).toBe(last)
  })

  it('AC-2: Escape cancels and never confirms the destructive action', () => {
    const { onConfirm, onDismiss } = renderConfirmation()
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(onDismiss).toHaveBeenCalledTimes(1)
    expect(onConfirm).not.toHaveBeenCalled()
  })

  it('AC-6: Escape is ignored while the action is in flight', () => {
    const { onConfirm, onDismiss } = renderConfirmation(true)
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(onDismiss).not.toHaveBeenCalled()
    expect(onConfirm).not.toHaveBeenCalled()
  })
})
