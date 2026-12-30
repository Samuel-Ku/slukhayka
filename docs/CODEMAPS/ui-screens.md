# UI Screens Module

<!-- Generated: 2026-08-16 | Updated: 2026-10-27 (2026 direction «Папір і голос» merged in #1490) -->

## Purpose

Every Compose screen plus the `ui/library/` helpers they compose. This is the
largest module in the app (~30 % of all Kotlin). Per ADR-0008 the screens read
the deep modules themselves — they receive module instances as constructor
parameters from the composition root, not through the ViewModel.

**Since #1490 the eight listener-facing surfaces have a «Папір і голос»
branch:** «Слухати», «Огляд», «Медіатека», «Друзі», «Досягнення»,
«Налаштування», сторінка книги; плеєр завжди в «Чорнилі» (рішення A, не
паперова гілка). A screen file usually has
both branches; the paper one is chosen by `LocalPaperInkDesign`, so keep the
legacy branch compiling and its test tags stable. The design contract, tokens
and accepted gaps: `docs/specs/2026-10-26-ui-refresh-2027.md`; component
inventory and the migration seam: `docs/CODEMAPS/ui-system.md`.

## Key Files

```
app/src/main/java/com/slukhayka/audiobooks/ui/screens/HomeScreen.kt            1395 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/BookDetailScreen.kt      1264 lines (composition + state)
app/src/main/java/com/slukhayka/audiobooks/ui/screens/bookdetail/BookDetailActions.kt
app/src/main/java/com/slukhayka/audiobooks/ui/screens/bookdetail/BookDetailHighlights.kt
app/src/main/java/com/slukhayka/audiobooks/ui/screens/bookdetail/BookDetailRows.kt
app/src/main/java/com/slukhayka/audiobooks/ui/screens/bookdetail/BookDetailDeleteModals.kt
app/src/main/java/com/slukhayka/audiobooks/ui/screens/bookdetail/BookDetailSections.kt
app/src/main/java/com/slukhayka/audiobooks/ui/screens/LibraryScreen.kt          985 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/PlayerScreen.kt           943 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/ListenScreen.kt           852 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/WebSourceBrowserScreen.kt 595 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/GlobalSearchResults.kt    242 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/Top100Screen.kt           236 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/PeopleScreen.kt           205 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/SeriesScreen.kt           201 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/SeriesIndexScreen.kt      ~130 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/CollectionsIndexScreen.kt  ~100 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/AuthorDiscovery.kt        ~305 lines  (Автори index + canonical author page)
app/src/main/java/com/slukhayka/audiobooks/ui/screens/SourceFeeds.kt            152 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/BookListScreen.kt         132 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/GenreScreen.kt             38 lines
app/src/main/java/com/slukhayka/audiobooks/ui/screens/PersonBooksScreen.kt       37 lines

app/src/main/java/com/slukhayka/audiobooks/ui/library/LibraryModel.kt   219 lines  (LibraryBook model)
app/src/main/java/com/slukhayka/audiobooks/ui/library/ListenComposer.kt 211 lines  (reorderable listen blocks)
app/src/main/java/com/slukhayka/audiobooks/ui/library/ListenPrefsStore.kt  82 lines
app/src/main/java/com/slukhayka/audiobooks/ui/library/BookPlayButton.kt   78 lines
app/src/main/java/com/slukhayka/audiobooks/ui/library/OutcomeMessages.kt  74 lines
app/src/main/java/com/slukhayka/audiobooks/ui/library/BookTimeline.kt     52 lines
app/src/main/java/com/slukhayka/audiobooks/ui/library/ResumeStart.kt      53 lines
```

## Screen Map

| Screen | Opened from | Purpose |
|---|---|---|
| `ListenScreen` | Tab «Слухати» (first tab, spec-9) | Listening panel: a fixed first slot for Continue and eight reorderable shelves via `ListenComposer`; «відкрити джерело» CTA for WebView sources |
| `HomeScreen` | Tab «Огляд» | Storefront: sections, genres, series, top-100, people, duration buckets, smart collections, union catalog, source feeds — every shelf is the canonical PosterCard/CycleCard, the feed rows the canonical BookRow |
| `LibraryScreen` | Tab «Медіатека» | Own library: works/editions, downloads, favourites, listening stats |
| `BookDetailScreen` | Any book card | Work page: editions (rendition cards, ADR-0011), chapters, «Інші начитки», related books, series-universe header |
| `PlayerScreen` | MiniPlayerBar tap | Full player: transport, bookmark dialog, sleep timer, speed sheet, debug overlay |
| `SeriesScreen` | Series link | Series/cycle page with universe membership |
| `GenreScreen` | Genre chip | «Аудіокниги жанру» listing |
| `Top100Screen` | Огляд | `/top-100.html` listing |
| `PeopleScreen` / `PersonBooksScreen` | Огляд | Виконавці/Автори index + one person's books |
| `GlobalSearchResults` | Search | Cross-source search results (merged) — canonical BookRow + MetadataChip |
| `SeriesIndexScreen` | Огляд «Серії» chip | Every series aggregated from the catalogue sections, deduplicated by URL |
| `CollectionsIndexScreen` | Огляд «Колекції» chip | Every matched smart collection, tapping a book resolves-and-plays |
| `AuthorDiscovery` | Огляд search / nav | Автори index + one author's works page (canonical IndexScreenScaffold) |
| `SourceFeeds` | Огляд | «Нове з кожного джерела» feed per adapter |
| `WebSourceBrowserScreen` | Listen CTA (debug only) | In-app WebView for Cloudflare-bound sources (sluhay) |
| `BookListScreen` | Series/Genre reuse | Generic book grid |

## Library Helpers (`ui/library/`)

- `LibraryModel` — `LibraryBook` UI model mapping DB rows (editions, sources,
  download state) to cards.
- `ListenComposer` — the spec-15 «Слухати» block engine: Continue stays first even with a legacy
  order. All nine blocks can be hidden. When Continue is hidden or unavailable,
  the mini-player provides transport for the active book.
- `BookPlayButton` / `BookTimeline` / `ResumeStart` / `OutcomeMessages` —
  small card widgets: play affordance, chapter progress bar, resume-position
  decision, and per-action user-facing message strings.

## Dependencies

- **Inbound:** `MainActivity` (tab + overlay dispatch), navigation state from `MainViewModel`
- **Outbound:** deep modules as parameters — `libraryEntries`, `sourceCatalog`,
  `listeningState`, `offlineDownloads`, `durationEnrichment`,
  `chapterDurationProbe`, `seriesUniverses`, `playerManager` (via ViewModel for player commands); `ui/theme/*`, `ui/components/*`, `ui/library/*`

## Common Tasks

| Task | Touch |
|---|---|
| Fix a visible screen bug | The screen file itself — most screens are self-contained composables reading module StateFlows |
| Change a card layout | The v1.4 canonical components in `ui/components/` (PosterCard/BookRow/CycleCard/MetadataChip) — never a new per-screen card |
| Reorder the Слухати panel | `ListenComposer.kt` block order + `MainViewModel` reorder actions |
| Add a new section to Огляд | `HomeScreen.kt` + `SourceCatalog` cache for the data |
| Change a 2026-direction surface | the screen's paper branch + `paperink/` primitives; record that surface's Roborazzi goldens |
| Move another screen to the 2026 direction | wrap it in `PaperInkThemedContent`, add the paper branch beside the legacy one |

## Known Issues / Notes

- Home/BookDetail/Player screens are each >900 lines — split candidates; keep
  their `testTag`s stable (Roborazzi snapshots + UI tests pin them).
- The screens' module parameters are wired once in `MainActivity` — new screens
  should follow the same parameter pattern instead of reaching for `App.instance`.
