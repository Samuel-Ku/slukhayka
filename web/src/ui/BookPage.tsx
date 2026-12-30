import { useEffect, useState } from 'react'
import { api } from '../api/client'
import { readWarm, WARM_CACHE_TTL_MS, warmKey, writeWarm } from '../api/warmCache'
import type { BookDetail, CatalogCard, SourceId } from '../worker/types'
import { canPlayBookFromDisplayedDetail, sourceNeedsBrowserSession } from './bookPlaybackAvailability'
import type { PlayIntent } from '../player/audioEngine'
import { EmptyState, EmptyStateRow, MetadataChip, PosterCard, SectionHeader } from './components'
import { useTranslate } from '../i18n/locale'
import type { ListenerProfile } from '../identity/listenerIdentity'
import type { NarrationRatingsStore, ReviewsStore } from '../reviews/store'
import { reviewWorkIdFor, ReviewsBlock } from './bookReviews'
import { CollectionRanking, collectionDocumentId, type PublishedCollection } from '../collections/collectionModel'
import type { CollectionsStore } from '../collections/store'
import { CollectionDetailSheet, CollectionsWithBookBlock } from './collectionReading'
import { mergeKeyFor, editionIdFor } from '../sync/edition'
import type { DomainStore, PersonRole } from '../local/domain'
import { personIdentityOf } from '../local/personIdentity'
import type { PersonBookmarkSyncController } from '../sync/personBookmarkController'

/**
 * spec-43/T3+T5 + W4.1 — сторінка книги: метадані, розділи, «Інші
 * начитки» (rendition cards, empty on web until a registry exists), «У
 * серії» і «Можливо, Тебе зацікавить» з реальних даних сторінки, і блок
 * «Відгуки» (spec-40 #277-#282) через store seam — відсутній без Firebase.
 */
export function BookPage({
  url,
  source,
  onOpenBook,
  onPlay,
  profile,
  reviewsStore,
  narrationRatingsStore,
  collectionsStore,
  domainStore,
  personBookmarks,
}: {
  url: string
  source: SourceId
  onOpenBook: (next: string, source: SourceId) => void
  onPlay?: (detail: BookDetail, chapterIndex: number, intent?: PlayIntent) => Promise<boolean>
  profile: ListenerProfile | null
  reviewsStore: ReviewsStore | null
  narrationRatingsStore: NarrationRatingsStore | null
  /** spec-51 (#697) — the shared-collections reader; null => no block at all. */
  collectionsStore?: CollectionsStore | null
  /** #582 W0.4 — person-bookmark state + toggle (buttons render only with both). */
  domainStore?: Pick<DomainStore, 'personBookmarkOf'>
  personBookmarks?: PersonBookmarkSyncController
}) {
  const t = useTranslate()
  const [detail, setDetail] = useState<BookDetail | null>(null)
  const [failed, setFailed] = useState(false)
  const [showingCachedBook, setShowingCachedBook] = useState(false)
  const [seriesBooks, setSeriesBooks] = useState<CatalogCard[]>([])
  // #582 W0.4 — Android's PersonBookmarkControl state: one boolean per role,
  // read fresh on mount (the screen remounts per book) and after each toggle.
  const [bookmarkedPeople, setBookmarkedPeople] = useState<Set<string>>(new Set())
  const [bookmarkReady, setBookmarkReady] = useState(false)
  // spec-51 (#697) — the public collections containing this book, and the
  // collection screen one of them opens.
  const [withBook, setWithBook] = useState<PublishedCollection[]>([])
  const [openedCollection, setOpenedCollection] = useState<PublishedCollection | null>(null)
  // #696 — collections THIS listener reported leave their surfaces at once
  // (Android's `reportedCollectionIds`); the complaint itself is not withdrawn.
  const [reportedIds, setReportedIds] = useState<Set<string>>(new Set())
  useEffect(() => {
    let alive = true
    setBookmarkReady(false)
    if (domainStore === undefined || personBookmarks === undefined) return
    void (async () => {
      const author = detail?.author ?? ''
      const narrator = detail?.narrator ?? ''
      const ids = await Promise.all([
        author === '' ? null : domainStore.personBookmarkOf(personIdentityOf('author', author).id),
        narrator === '' ? null : domainStore.personBookmarkOf(personIdentityOf('narrator', narrator).id),
      ])
      if (!alive) return
      setBookmarkedPeople(new Set(ids.filter((row) => row !== null).map((row) => row!.personId)))
      setBookmarkReady(true)
    })()
    return () => { alive = false }
  }, [domainStore, personBookmarks, detail?.author, detail?.narrator])

  useEffect(() => {
    let alive = true
    setDetail(null)
    setFailed(false)
    setShowingCachedBook(false)
    api.book(source, url).then(async (result) => {
      if (!alive) return
      if (result === null) {
        const cached = await readWarm<BookDetail & { chaptersComplete?: boolean }>(warmKey('book', source, url), WARM_CACHE_TTL_MS)
        if (!alive) return
        if (cached === null) setFailed(true)
        else {
          // Older projections may have dropped signed tracks and shifted chapter indices.
          setDetail(cached.chaptersComplete === true ? cached : { ...cached, chapters: [] })
          setShowingCachedBook(true)
        }
      } else {
        setDetail(result)
        setShowingCachedBook(false)
        // A browser-session Source may expose a temporary cookie-bound stream
        // URL. Keep its public metadata warm, but never persist that locator
        // as if another browser session could replay it.
        const cacheValue = sourceNeedsBrowserSession(source)
          ? { ...result, chapters: [] }
          : publicBookProjection(result)
        void writeWarm(warmKey('book', source, url), cacheValue)
      }
    })
    return () => {
      alive = false
    }
  }, [url, source])

  // W4.1 — «У серії»: the other volumes of the book's series, fetched once
  // per opened book through the catalogue seam (Android's
  // fetchSeriesBooks minus the book itself). A missing/failing series page
  // degrades to an empty row — the canonical empty state, never an error.
  const seriesUrl = detail?.series?.url
  useEffect(() => {
    let alive = true
    setSeriesBooks([])
    if (!seriesUrl) return
    void api.catalog(source, seriesUrl).then((parsed) => {
      if (!alive || parsed === null) return
      const cards = parsed.sections.flatMap((section) => section.cards)
      setSeriesBooks(cards.filter((card) => card.url !== url))
    })
    return () => {
      alive = false
    }
  }, [source, seriesUrl, url])

  // spec-51 (#697) — the Work identity is derived BEFORE the loading returns
  // so the collections effect stays above them (hooks are unconditional).
  const mergeKey = detail === null ? '' : mergeKeyFor(detail.title, detail.author)
  const editionId = detail === null ? '' : editionIdFor(mergeKey, url, detail.narrator ?? '', detail.language ?? '')
  const workId = detail === null ? '' : reviewWorkIdFor(mergeKey, editionId)

  // One read per open book. A failed read keeps the last good list, a real
  // empty clears it, data replaces it — Android's stale fallback (#692).
  useEffect(() => {
    let alive = true
    if (collectionsStore === undefined || collectionsStore === null || workId === '') {
      setWithBook([])
      return
    }
    void collectionsStore.readContaining(workId).then((result) => {
      if (!alive) return
      if (result.kind === 'data') setWithBook(CollectionRanking.top(result.collections))
      else if (result.kind === 'empty') setWithBook([])
    })
    return () => {
      alive = false
    }
  }, [collectionsStore, workId])

  // After a stored vote the server aggregate is the truth: re-read the block
  // rather than inventing the new average, and re-point the open sheet at the
  // fresh document so it shows the same numbers.
  const refreshCollections = (): void => {
    if (collectionsStore === undefined || collectionsStore === null || workId === '') return
    void collectionsStore.readContaining(workId).then((result) => {
      if (result.kind !== 'data') {
        if (result.kind === 'empty') setWithBook([])
        return
      }
      const ranked = CollectionRanking.top(result.collections)
      setWithBook(ranked)
      setOpenedCollection((current) =>
        current === null
          ? null
          : ranked.find((entry) => collectionDocumentId(entry) === collectionDocumentId(current)) ?? current,
      )
    })
  }

  // The reporter's own surfaces drop a complaint they just made — the shared
  // count (three unique complaints) is not what hides it for them.
  const visibleWithBook = withBook.filter((collection) => !reportedIds.has(collectionDocumentId(collection)))

  if (failed) return <EmptyState message={t('bookFailed')} />
  if (detail === null) return <EmptyState message={t('loadingBook')} />

  const canPlay = canPlayBookFromDisplayedDetail(source, showingCachedBook)
  const requiresFreshSession = !canPlay && sourceNeedsBrowserSession(source)
  // #582 W0.4 — the byline's people, blank-safe for the identity computation.
  const bylineAuthor = detail.author ?? ''
  const bylineNarrator = detail.narrator ?? ''

  return (
    <article>
      <h1>{detail.title}</h1>
      {showingCachedBook && <p className="notice" role="status" aria-live="polite">{t('cachedBookNotice')}</p>}
      {requiresFreshSession && (
        <p className="notice" role="status" aria-live="polite">
          {t('sessionCheckHint')}{' '}
          <a href={url} target="_blank" rel="noreferrer">{t('openSourcePage')}</a>
        </p>
      )}
      <p className="byline">
        {detail.author}
        {detail.narrator ? t('readBy', { narrator: detail.narrator }) : ''}
      </p>
      {/* #582 W0.4 — Android's PersonBookmarkControl on the byline: one
          toggle per person, present only when the bookmark seam is (never
          dead buttons). The star shows the honest local state. */}
      {domainStore !== undefined && personBookmarks !== undefined && (
        <p className="byline-bookmarks" style={{ display: 'flex', gap: 6, flexWrap: 'wrap', marginTop: 6 }}>
          {bylineAuthor !== '' && (
            <PersonBookmarkButton
              role="author"
              name={bylineAuthor}
              bookmarked={bookmarkReady && bookmarkedPeople.has(personIdentityOf('author', bylineAuthor).id)}
              onToggle={async () => {
                await personBookmarks.toggle('author', bylineAuthor)
                const row = await domainStore.personBookmarkOf(personIdentityOf('author', bylineAuthor).id)
                setBookmarkedPeople((prev) => {
                  const next = new Set(prev)
                  if (row !== null) next.add(row.personId)
                  else next.delete(personIdentityOf('author', bylineAuthor).id)
                  return next
                })
              }}
            />
          )}
          {bylineNarrator !== '' && (
            <PersonBookmarkButton
              role="narrator"
              name={bylineNarrator}
              bookmarked={bookmarkReady && bookmarkedPeople.has(personIdentityOf('narrator', bylineNarrator).id)}
              onToggle={async () => {
                await personBookmarks.toggle('narrator', bylineNarrator)
                const row = await domainStore.personBookmarkOf(personIdentityOf('narrator', bylineNarrator).id)
                setBookmarkedPeople((prev) => {
                  const next = new Set(prev)
                  if (row !== null) next.add(row.personId)
                  else next.delete(personIdentityOf('narrator', bylineNarrator).id)
                  return next
                })
              }}
            />
          )}
        </p>
      )}
      {detail.coverImageUrl && <img className="cover" src={detail.coverImageUrl} alt="" loading="lazy" />}
      {detail.genres.length > 0 && (
        <p className="genres">
          {detail.genres.map((genre) => <MetadataChip key={genre} kind="plain">{genre}</MetadataChip>)}
        </p>
      )}
      {detail.descriptionHtml && (
        <div className="description">
          {detail.descriptionHtml.split('\n').map((paragraph, i) => (
            <p key={i}>{paragraph}</p>
          ))}
        </div>
      )}

      <SectionHeader level="section" title={t('chapters')} count={detail.chapters.length > 0 ? detail.chapters.length : undefined} />
      {detail.chapters.length === 0 ? (
        <EmptyStateRow message={t('noChapters')} />
      ) : (
        <ol className="chapters">
          {detail.chapters.map((chapter, idx) => (
            <li key={chapter.streamUrl} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span>{chapter.title}</span>
              {onPlay && canPlay && (
                <button
                  onClick={() => { void onPlay(detail, idx, { explicitChapter: true }) }}
                  aria-label={t('listenChapterAria', { title: chapter.title })}
                  style={{ background: 'var(--accent)', color: 'var(--accent-contrast)', border: 'none', borderRadius: 999, padding: '4px 12px' }}
                >
                  ▶
                </button>
              )}
            </li>
          ))}
        </ol>
      )}

      {detail.otherNarrations.length > 0 && (
        <>
          <SectionHeader level="section" title={t('otherNarrations')} count={detail.otherNarrations.length} />
          <ul className="narrations">
            {detail.otherNarrations.map((card) => (
              <li key={card.url}>
                <button onClick={() => onOpenBook(card.url, source)}>{`${card.title} — ${card.author}`}</button>
              </li>
            ))}
          </ul>
        </>
      )}

      {/* W4.1 — «У серії»: the other volumes of this book's series, the book
          itself excluded (Android's row verbatim). Empty = absent. */}
      {seriesBooks.length > 0 && (
        <>
          <SectionHeader level="section" title={t('inSeries')} count={seriesBooks.length} />
          <ul className="poster-row">
            {seriesBooks.map((card) => (
              <li key={card.url}>
                <PosterCard
                  coverUrl={card.coverImageUrl}
                  title={card.title}
                  author={card.author || undefined}
                  onClick={() => onOpenBook(card.url, source)}
                  openAriaLabel={t('openBookPosterAria', { title: card.title })}
                />
              </li>
            ))}
          </ul>
        </>
      )}

      {/* W4.1 — «Можливо, Тебе зацікавить»: the page's own related posters. */}
      {detail.relatedBooks.length > 0 && (
        <>
          <SectionHeader level="section" title={t('maybeInterest')} count={detail.relatedBooks.length} />
          <ul className="poster-row">
            {detail.relatedBooks.map((card) => (
              <li key={card.url}>
                <PosterCard
                  coverUrl={card.coverImageUrl}
                  title={card.title}
                  author={card.author || undefined}
                  onClick={() => onOpenBook(card.url, source)}
                  openAriaLabel={t('openBookPosterAria', { title: card.title })}
                />
              </li>
            ))}
          </ul>
        </>
      )}

      {/* spec-51 (#697) — «Добірки з цією книгою»: the ranked visible
          collections that contain this book. No rows → no block at all. */}
      {visibleWithBook.length > 0 && (
        <CollectionsWithBookBlock collections={visibleWithBook} onOpen={setOpenedCollection} />
      )}

      {/* W4.1 — «Відгуки»: the block exists ONLY when the store does (no
          Firebase config → no block, Android's contract). The narration
          rating row sits beside the current rendition. */}
      {reviewsStore && narrationRatingsStore && (
        <ReviewsBlock
          workId={workId}
          bookTitle={detail.title}
          defaultEditionTag={detail.narrator ?? ''}
          editionOptions={[detail.narrator ?? '', ...detail.otherNarrations.map((card) => card.author)]}
          sourceRating={detail.rating}
          profile={profile}
          store={reviewsStore}
          narrationRatingsStore={narrationRatingsStore}
          narrationEditionId={editionId}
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
    </article>
  )
}

/** #582 W0.4 — the byline's one-person bookmark control (Android's control). */
function PersonBookmarkButton({ role, name, bookmarked, onToggle }: {
  role: PersonRole
  name: string
  bookmarked: boolean
  onToggle: () => Promise<void>
}) {
  const t = useTranslate()
  return (
    <button
      type="button"
      onClick={() => void onToggle()}
      aria-label={bookmarked
        ? t('personBookmarkRemoveAria', { name })
        : t('personBookmarkAddAria', { name })}
      aria-pressed={bookmarked}
      style={{
        background: 'none',
        border: '1px solid var(--line)',
        borderRadius: 999,
        padding: '4px 10px',
        color: bookmarked ? 'var(--accent)' : 'var(--fg)',
        cursor: 'pointer',
      }}
    >
      {bookmarked ? '★' : '☆'} {t(role === 'author' ? 'personRoleAuthor' : 'personRolePerformer')}
    </button>
  )
}

/** Keeps only direct tracks that another local browser context can safely reuse. */
export function publicBookProjection(detail: BookDetail): BookDetail & { chaptersComplete: boolean } {
  const chapters = detail.chapters.filter((chapter) => !hasPrivateStreamParameter(chapter.streamUrl))
  return {
    ...detail,
    chapters,
    chaptersComplete: chapters.length === detail.chapters.length,
  }
}

function hasPrivateStreamParameter(streamUrl: string): boolean {
  try {
    // A query can be a vendor-specific signed token (for example an AWS
    // signature). There is no safe allowlist for a URL we did not issue.
    return new URL(streamUrl).search.length > 0
  } catch {
    return true
  }
}
