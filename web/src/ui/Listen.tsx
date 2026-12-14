/**
 * #585 W2.1 — the Слухати tab answers «що я слухаю?» exactly like
 * Android's ListenScreen (ADR-0015): the eight rule-based shelves, each
 * with its one-line reason, the hero deduplicated out of every other
 * block, and ONE «Керувати полицями» sheet owning reorder / hide /
 * restore. The order lives in IndexedDB (ListenPrefsStore, R-W8) —
 * local-only, never synced, fully reversible.
 *
 * Platform deltas (honest): shelf rows are not openable yet — a synced or
 * saved Work carries no Source URL on web (joining with the Огляд/книга
 * sources is its own step); NEXT_IN_SERIES / TRAVEL / FAVORITE_AUTHORS
 * have no web data source yet and stay absent until their data exists —
 * Android's own cold-start rule, never a fabricated shelf.
 */
import { useEffect, useMemo, useRef, useState } from 'react'
import type { DomainStore } from '../local/domain'
import type { EditionLinkStore } from '../local/editionLinks'
import type { ListenerDatabase } from '../local/listeningState'
import { LISTEN_BLOCK_IDS, ListenPrefsStore, type ListenBlockId, type ListenPrefsRow } from '../local/listenPrefs'
import { RecommendationPrefsStore } from '../local/recommendationPrefs'
import { useTranslate } from '../i18n/locale'
import type { StringKey } from '../i18n/strings'
import type { ListenerProfile } from '../identity/listenerIdentity'
import { CollectionRanking, collectionDocumentId, type PublishedCollection } from '../collections/collectionModel'
import type { CollectionsStore } from '../collections/store'
import { BookRow, EmptyState, EmptyStateRow, SectionHeader, TabHeader } from './components'
import { CollectionDetailSheet, CollectionsRail } from './collectionReading'
import { buildLibraryViews, type LibraryBookView } from './libraryModel'
import { composeListenBlocks, deduplicateListenShelves, type ListenBlock } from './listenComposer'
import { trapFocus } from './focusTrap'

/** One label per block id — the manage sheet's vocabulary. */
const BLOCK_TITLE_KEYS: Record<ListenBlockId, StringKey> = {
  hero: 'listenHeroTitle',
  'almost-done': 'listenAlmostDoneTitle',
  return: 'listenReturnTitle',
  'next-in-series': 'listenNextInSeriesTitle',
  travel: 'listenTravelTitle',
  short: 'listenShortTitle',
  'favorite-authors': 'listenFavoriteAuthorsTitle',
  'recently-added': 'listenRecentlyAddedTitle',
}

export function blockTitleKey(id: ListenBlockId): StringKey {
  return BLOCK_TITLE_KEYS[id]
}

export function Listen({ domainStore, linkStore, listening, prefsStore, recommendationPrefs, collectionsStore, profile, onBrowse }: {
  domainStore: DomainStore
  linkStore: EditionLinkStore
  listening: Pick<ListenerDatabase, 'allSnapshots'>
  prefsStore: ListenPrefsStore
  /** #586 W2.2 — the local Recommendation Preference store («Не цікаво»). */
  recommendationPrefs: RecommendationPrefsStore
  /** spec-51 (#697) — the shared-collections reader; null => no rail at all. */
  collectionsStore?: CollectionsStore | null
  /** spec-51 (#694/#696) — the listener identity behind a vote or a complaint. */
  profile?: ListenerProfile | null
  /**
   * #1997 — go to «Огляд» from the no-matching-shelf empty state; the root
   * owns tab selection (App's selectRoot). Absent => no such action.
   */
  onBrowse?: () => void
}) {
  const t = useTranslate()
  const [views, setViews] = useState<LibraryBookView[] | null>(null)
  // #1997 — a rejected store read is an honest error + retry, never an
  // endless «Завантажуємо…»; retry bumps the attempt and re-reads.
  const [loadFailed, setLoadFailed] = useState(false)
  const [loadAttempt, setLoadAttempt] = useState(0)
  const [prefs, setPrefs] = useState<ListenPrefsRow>({ id: 'listen', order: [], hidden: [] })
  // #586 W2.2 — «Не цікаво» mergeKeys; the HIDE_WORK preference targets.
  const [dismissed, setDismissed] = useState<string[]>([])
  const [manageOpen, setManageOpen] = useState(false)
  // spec-51 (#697) — «Добірки слухачів»: the ranked top public collections and
  // the collection screen one of them opens. Absent without a store.
  const [collectionsRail, setCollectionsRail] = useState<PublishedCollection[]>([])
  const [openedCollection, setOpenedCollection] = useState<PublishedCollection | null>(null)
  // #696 — a complaint this listener made leaves the rail at once.
  const [reportedIds, setReportedIds] = useState<Set<string>>(new Set())
  const manageButtonRef = useRef<HTMLButtonElement | null>(null)
  const sheetWasOpen = useRef(false)

  useEffect(() => {
    let alive = true
    void Promise.all([domainStore.libraryEntries(), linkStore.all(), listening.allSnapshots(), prefsStore.load(), recommendationPrefs.all()]).then(
      ([entries, links, snapshots, loadedPrefs, loadedPreferences]) => {
        if (!alive) return
        setLoadFailed(false)
        setViews(buildLibraryViews(entries, links, snapshots))
        setPrefs(loadedPrefs)
        setDismissed(loadedPreferences.filter((p) => p.kind === 'HIDE_WORK').map((p) => p.targetKey))
      },
      () => {
        if (!alive) return
        setLoadFailed(true)
      },
    )
    return () => {
      alive = false
    }
  }, [domainStore, linkStore, listening, prefsStore, recommendationPrefs, loadAttempt])

  const retryLoad = (): void => {
    setLoadFailed(false)
    setViews(null)
    setLoadAttempt((attempt) => attempt + 1)
  }

  const blocks: ListenBlock[] = useMemo(() => {
    if (views === null) return []
    // An emptied shelf (its only book claimed by a higher one) renders
    // nothing — empty shelves are not a thing; the empty STATE is for the
    // whole screen.
    return deduplicateListenShelves(
      composeListenBlocks(views, { order: prefs.order, hidden: prefs.hidden }, dismissed, { now: Date.now() }),
    ).filter((block) => block.books.length > 0)
  }, [views, prefs, dismissed])

  // #1997 — the shelves that compose BEFORE the listener's hidden filter,
  // Android's `composedBlocks` in listenContentFor: re-compose with no
  // hidden ids (the composition rules themselves are unchanged), deduped
  // and non-empty exactly like the visible list. «Усі полиці приховано»
  // needs one such shelf to bring back; stale hidden ids alone do not.
  const composedBlocks: ListenBlock[] = useMemo(() => {
    if (views === null) return []
    return deduplicateListenShelves(
      composeListenBlocks(views, { order: prefs.order, hidden: [] }, dismissed, { now: Date.now() }),
    ).filter((block) => block.books.length > 0)
  }, [views, prefs, dismissed])

  // The focus-return contract: the sheet takes focus when it opens; the
  // manage button regains it when the sheet closes.
  useEffect(() => {
    if (manageOpen) {
      sheetWasOpen.current = true
      return
    }
    if (sheetWasOpen.current) {
      sheetWasOpen.current = false
      manageButtonRef.current?.focus()
    }
  }, [manageOpen])

  const savePrefs = async (next: Omit<ListenPrefsRow, 'id'>): Promise<void> => {
    await prefsStore.save(next)
    setPrefs({ id: 'listen', ...next })
  }

  /** #586 W2.2 — «Не цікаво»: a local HIDE_WORK preference, reversible from Рекомендації. */
  const dismissBook = (mergeKey: string): void => {
    void recommendationPrefs.add('HIDE_WORK', mergeKey, mergeKey).then(() => {
      setDismissed((current) => (current.includes(mergeKey) ? current : [...current, mergeKey]))
    })
  }

  // spec-51 (#697) — one bounded read of the public rail; the shared ranking
  // already ordered it. No store (no Firebase) → no rail, never a fake shelf.
  useEffect(() => {
    let alive = true
    if (collectionsStore === undefined || collectionsStore === null) {
      setCollectionsRail([])
      return
    }
    void collectionsStore.topPublic(CollectionRanking.DEFAULT_LIMIT).then((collections) => {
      if (alive) setCollectionsRail(collections)
    })
    return () => {
      alive = false
    }
  }, [collectionsStore])

  // After a stored vote the server aggregate is the truth: re-read the rail
  // rather than inventing the new average, and re-point the open sheet.
  const refreshCollections = (): void => {
    if (collectionsStore === undefined || collectionsStore === null) return
    void collectionsStore.topPublic(CollectionRanking.DEFAULT_LIMIT).then((collections) => {
      setCollectionsRail(collections)
      setOpenedCollection((current) =>
        current === null
          ? null
          : collections.find((entry) => collectionDocumentId(entry) === collectionDocumentId(current)) ?? current,
      )
    })
  }

  const visibleRail = collectionsRail.filter((collection) => !reportedIds.has(collectionDocumentId(collection)))

  return (
    <div>
      <TabHeader
        title={t('tabListen')}
        action={
          <button
            type="button"
            ref={manageButtonRef}
            onClick={() => setManageOpen(true)}
            aria-label={t('listenManageAria')}
            aria-haspopup="dialog"
            style={{ background: 'none', border: '1px solid var(--line)', borderRadius: 999, padding: '4px 12px', color: 'var(--fg)' }}
          >
            ☰
          </button>
        }
      />

      {loadFailed ? (
        <EmptyState
          message={t('listenLoadFailed')}
          actions={(
            <button type="button" onClick={retryLoad}>
              {t('retry')}
            </button>
          )}
        />
      ) : views === null ? (
        <EmptyStateRow message={t('loading')} />
      ) : blocks.length === 0 ? (
        // #1997 — Android's listenContentFor: an empty library keeps the
        // fresh-install hint; books present but every composed shelf
        // hidden is the listener's own choice (visible way back to
        // «Керувати полицями»); books present and nothing composes at
        // all — stale hidden ids included — is «Поки немає жодної
        // полиці» with the way to «Огляд».
        views.length === 0 ? (
          <EmptyState icon="🎧" message={t('listenEmptyTitle')} hint={t('listenEmptyHint')} />
        ) : composedBlocks.length > 0 && prefs.hidden.length > 0 ? (
          <EmptyState
            icon="🎧"
            message={t('listenAllHiddenTitle')}
            hint={t('listenAllHiddenHint')}
            actions={(
              <button type="button" onClick={() => setManageOpen(true)}>
                {t('manageTitle')}
              </button>
            )}
          />
        ) : (
          <EmptyState
            icon="🎧"
            message={t('listenNoMatchingTitle')}
            hint={t('listenNoMatchingHint')}
            actions={onBrowse === undefined ? undefined : (
              <button type="button" onClick={onBrowse}>
                {t('tabCatalog')}
              </button>
            )}
          />
        )
      ) : (
        blocks.map((block) => (
          <section key={block.id}>
            <SectionHeader
              level="group"
              title={t(block.titleKey)}
              hint={block.reason === undefined ? undefined : t(block.reason.key, block.reason.params)}
            />
            <ul className="card-list">
              {block.books.map((book) => (
                <BookRow
                  key={`${block.id}-${book.mergeKey}`}
                  title={book.title}
                  subtitle={book.author}
                  // The hero is the resume CTA — no dismiss on it (Android's
                  // ListenHeroCard); the «Не цікаво» ✕ lives on shelf rows.
                  actions={block.id === 'hero' ? undefined : (
                    <button
                      type="button"
                      className="bookrow-dismiss"
                      onClick={() => dismissBook(book.mergeKey)}
                      aria-label={t('notInterestedAria', { title: book.title })}
                    >
                      ✕
                    </button>
                  )}
                />
              ))}
            </ul>
          </section>
        ))
      )}

      {/* spec-51 (#697) — «Добірки слухачів»: community, not a personal shelf,
          so it renders even when the listener's own shelves are empty. */}
      <CollectionsRail collections={visibleRail} onOpen={setOpenedCollection} />

      {manageOpen && (
        <ManageShelvesSheet
          prefs={prefs}
          onClose={() => setManageOpen(false)}
          onSave={(next) => void savePrefs(next)}
        />
      )}

      {openedCollection && (
        <CollectionDetailSheet
          collection={openedCollection}
          profile={profile}
          collectionsStore={collectionsStore}
          onClose={() => setOpenedCollection(null)}
          onCollectionChanged={refreshCollections}
          onReported={(documentId) => setReportedIds((current) => new Set(current).add(documentId))}
        />
      )}
    </div>
  )
}

/** ADR-0015's one chrome entry: reorder, hide and restore for the eight blocks. */
export function ManageShelvesSheet({ prefs, onClose, onSave }: {
  prefs: ListenPrefsRow
  onClose: () => void
  onSave: (next: Omit<ListenPrefsRow, 'id'>) => void
}) {
  const t = useTranslate()
  const headingRef = useRef<HTMLHeadingElement | null>(null)
  const sheetRef = useRef<HTMLDivElement | null>(null)

  useEffect(() => {
    headingRef.current?.focus()
    // Android dismisses with Back; Escape is the web's Back. The sheet also
    // declares itself a modal dialog (#1841), so Tab/Shift+Tab stay inside.
    const onKey = (event: KeyboardEvent): void => {
      if (event.key === 'Escape') onClose()
      else if (event.key === 'Tab') trapFocus(sheetRef.current, event)
    }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [onClose])

  // The full working order: the user's permutation over all eight ids.
  const [order, setOrder] = useState<ListenBlockId[]>(() => {
    const known = prefs.order.filter((id) => LISTEN_BLOCK_IDS.includes(id))
    return [...known, ...LISTEN_BLOCK_IDS.filter((id) => !known.includes(id))]
  })
  const hidden = new Set(prefs.hidden)
  const visibleOrder = order.filter((id) => !hidden.has(id))
  const hiddenOrder = order.filter((id) => hidden.has(id))

  const commit = (nextOrder: ListenBlockId[], nextHidden: ListenBlockId[]): void => {
    setOrder(nextOrder)
    onSave({ order: nextOrder, hidden: nextHidden })
  }

  const move = (id: ListenBlockId, delta: -1 | 1): void => {
    const list = [...order]
    const index = list.indexOf(id)
    const target = index + delta
    if (index < 0 || target < 0 || target >= list.length) return
    ;[list[index], list[target]] = [list[target], list[index]]
    commit(list, [...hidden])
  }

  const setHidden = (id: ListenBlockId, isHidden: boolean): void => {
    const nextHidden = isHidden
      ? [...hidden, id]
      : [...hidden].filter((candidate) => candidate !== id)
    commit([...order], nextHidden)
  }

  const renderRow = (id: ListenBlockId, isHiddenRow: boolean) => (
    <li key={id} className="manage-row">
      <span className="manage-row-title">{t(blockTitleKey(id))}</span>
      {!isHiddenRow && (
        <>
          <button type="button" onClick={() => move(id, -1)} aria-label={t('manageMoveUpAria', { title: t(blockTitleKey(id)) })}>↑</button>
          <button type="button" onClick={() => move(id, 1)} aria-label={t('manageMoveDownAria', { title: t(blockTitleKey(id)) })}>↓</button>
        </>
      )}
      <button
        type="button"
        className={isHiddenRow ? undefined : 'manage-danger'}
        onClick={() => setHidden(id, !isHiddenRow)}
        aria-label={isHiddenRow ? t('manageRestoreAria', { title: t(blockTitleKey(id)) }) : t('manageHideAria', { title: t(blockTitleKey(id)) })}
      >
        {isHiddenRow ? '↺' : '✕'}
      </button>
    </li>
  )

  return (
    <div className="lib-dialog-backdrop" onClick={onClose}>
      <div
        ref={sheetRef}
        className="lib-sheet"
        role="dialog"
        aria-modal="true"
        aria-label={t('manageTitle')}
        onClick={(event) => event.stopPropagation()}
      >
        <div className="lib-sheet-head">
          <h2 ref={headingRef} tabIndex={-1} className="lib-sheet-title">{t('manageTitle')}</h2>
          <button type="button" className="tabheader-btn" onClick={onClose}>✕</button>
        </div>
        <p className="lib-sheet-hint">{t('manageHint')}</p>
        <ul className="manage-list">{visibleOrder.map((id) => renderRow(id, false))}</ul>
        {hiddenOrder.length > 0 && (
          <>
            <SectionHeader level="section" title={t('manageHiddenHeading')} />
            <ul className="manage-list">{hiddenOrder.map((id) => renderRow(id, true))}</ul>
          </>
        )}
        <div className="lib-dialog-actions">
          <button type="button" onClick={onClose}>{t('manageDone')}</button>
        </div>
      </div>
    </div>
  )
}
