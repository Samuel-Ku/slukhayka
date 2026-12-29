// @vitest-environment jsdom
/**
 * W3.2 — the catalogue indexes: the «Швидкі переходи» nav row (five chips,
 * Android's order), the four pushed index screens on the shared chassis
 * (canonical titles, honest counts, canonical empty states), ranked ТОП 100
 * rows with real durations, people rows with their carried counts, and the
 * focus-return contract on back.
 */
import * as indexes from './catalogIndexes'
import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import 'fake-indexeddb/auto'
import { IDBFactory } from 'fake-indexeddb'
import { api } from '../api/client'
import { setUiLocale } from '../i18n/locale'
import { warmKey } from '../api/warmCache'
import { Catalog } from './Catalog'
import { PeopleIndexPanel, SeriesIndexPanel, Top100IndexPanel } from './catalogIndexes'
import type { ParsedCatalog, UnifiedWorkPage } from '../worker/types'

const page: UnifiedWorkPage = {
  works: [
    {
      id: 'w-more',
      mergeKey: 'старий і море|ернест гемінґвей',
      title: 'Старий і море',
      author: 'Ернест Гемінґвей',
      editions: [{ id: 'e1', sources: [{ sourceId: 'sound-books', url: 'https://s/old-man' }] }],
    },
  ],
}

const fourreadHome: ParsedCatalog = {
  sections: [
    { id: 'new-arrivals', title: 'Новинки', cards: [] },
    { id: 'series', title: 'Цикли', cards: [
      { url: 'https://4read.org/xfsearch/cikl/poemy/', title: 'Шевченківські поеми', author: '' },
      { url: 'https://4read.org/xfsearch/cikl/kobzar/', title: 'Кобзарівський цикл', author: '' },
    ] },
  ],
}

const top100: ParsedCatalog = {
  sections: [{
    id: 'top100',
    title: 'ТОП 100',
    cards: [
      { url: 'https://4read.org/6945-chorti.html', title: 'Чорти', author: 'Джо Аберкромбі', durationSeconds: 21 * 3600 + 42 * 60 + 42 },
      { url: 'https://4read.org/7001-vkrady.html', title: 'Вкради мене... Зараз!', author: 'Сергій Оріанець', durationSeconds: 8 * 3600 + 5 * 60 },
    ],
  }],
}

const readers: ParsedCatalog = {
  sections: [{
    id: 'people',
    title: 'Виконавці',
    cards: [
      { url: 'https://4read.org/xfsearch/chitaet/Ада Роговцева/', title: 'Ада Роговцева', author: '', count: 23 },
      { url: 'https://4read.org/xfsearch/chitaet/Аліна Лукащук/', title: 'Аліна Лукащук', author: '', count: 1 },
    ],
  }],
}

const authors: ParsedCatalog = {
  sections: [{
    id: 'people',
    title: 'Автори',
    cards: [
      { url: 'https://4read.org/xfsearch/avtor/Леся Українка/', title: 'Леся Українка', author: '', count: 7 },
    ],
  }],
}

function catalogMock(url?: string): ParsedCatalog | null {
  if (url === undefined) return fourreadHome
  if (url.endsWith('/top-100.html')) return top100
  if (url.endsWith('/readers.html')) return readers
  return null
}

beforeEach(() => {
  globalThis.indexedDB = new IDBFactory()
  setUiLocale('uk')
  vi.spyOn(api, 'workFeed').mockResolvedValue(page)
  vi.spyOn(api, 'workSearch').mockResolvedValue(page)
  vi.spyOn(api, 'catalog').mockImplementation(async (_source, url) => catalogMock(url))
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  window.localStorage.clear()
})

it('keeps local collections available without exposing unserved indexes', async () => {
  render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />)
  await screen.findByRole('button', { name: 'Колекції' })
  expect(screen.queryAllByRole('button', { name: /^(ТОП 100|Виконавці|Автори|Серії)$/ })).toHaveLength(0)
  expect(api.catalog).not.toHaveBeenCalledWith('fourread')
})

describe('W3.2 indexes when the worker serves the fixture source', () => {
  beforeEach(() => {
    vi.spyOn(indexes, 'fourreadIndexesAvailable').mockReturnValue(true)
  })
  it('renders the five navigation chips in Android order', async () => {
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />)
    await waitFor(() => expect(screen.getByRole('heading', { level: 2, name: 'Швидкі переходи' })).toBeTruthy())
    const names = ['ТОП 100', 'Виконавці', 'Автори', 'Серії', 'Колекції']
    const chips = screen.getAllByRole('button', { name: name => names.includes(name) })
    expect(chips.map(chip => chip.textContent?.trim())).toEqual(names)
  })

  it('ТОП 100 shows ranked rows with real durations and an honest count; back returns', async () => {
    const user = userEvent.setup()
    const openBook = vi.fn()
    render(<Catalog onOpenBook={openBook} onPlay={vi.fn(async () => true)} />)
    await waitFor(() => expect(screen.getByRole('button', { name: 'ТОП 100' })).toBeTruthy())
    await user.click(screen.getByRole('button', { name: 'ТОП 100' }))

    await waitFor(() => expect(screen.getByRole('heading', { level: 2, name: /ТОП 100/ })).toBeTruthy())
    // The honest count rides the header (R10 / ADR-0033) — but only once
    // useFourreadSection's async read (IndexedDB warm cache + api.catalog)
    // lands, so it needs its own wait rather than a sync check after the
    // immediately-rendered /ТОП 100/ title.
    await waitFor(() => expect(screen.getByRole('heading', { level: 2, name: /· 2$/ })).toBeTruthy())
    const rows = screen.getAllByRole('button', { name: /Відкрити книгу:/ })
    expect(rows).toHaveLength(2)
    // Rank badges are 1-based list order.
    expect(rows[0]!.textContent).toContain('1')
    expect(rows[0]!.textContent).toContain('Чорти')
    expect(rows[1]!.textContent).toContain('2')
    expect(rows[1]!.textContent).toContain('Вкради мене... Зараз!')
    // The real duration rides the row's trailing line (honest totals).
    expect(screen.getByText('21 год 43 хв')).toBeTruthy()

    await user.click(rows[0]!)
    expect(openBook).toHaveBeenCalledWith('https://4read.org/6945-chorti.html', 'fourread')

    await user.click(screen.getByRole('button', { name: '← Назад' }))
    await waitFor(() => expect(screen.getByRole('heading', { level: 2, name: 'Швидкі переходи' })).toBeTruthy())
  })

  it('Серії opens the CycleCard grid from the homepage series section', async () => {
    const user = userEvent.setup()
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />)
    await waitFor(() => expect(screen.getByRole('button', { name: 'Серії' })).toBeTruthy())
    await user.click(screen.getByRole('button', { name: 'Серії' }))

    await waitFor(() => expect(screen.getByRole('heading', { level: 2, name: /Серії/ })).toBeTruthy())
    // The count appears only once the series snapshot really loaded.
    await waitFor(() => expect(screen.getByRole('button', { name: 'Відкрити цикл: Шевченківські поеми' })).toBeTruthy())
    expect(screen.getByRole('button', { name: 'Відкрити цикл: Кобзарівський цикл' })).toBeTruthy()
    expect(screen.getByRole('heading', { level: 2, name: /· 2$/ })).toBeTruthy()
  })

  it('Колекції opens the matched collections with their own headers', async () => {
    const user = userEvent.setup()
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />)
    await waitFor(() => expect(screen.getByRole('button', { name: 'Колекції' })).toBeTruthy())
    await user.click(screen.getByRole('button', { name: 'Колекції' }))

    await waitFor(() => expect(screen.getByRole('heading', { level: 2, name: /Колекції/ })).toBeTruthy())
    // «Старий і море» matches the shipped nobel.json asset — and the match
    // exists only once visibleWorks has loaded, so it needs its own wait.
    await waitFor(() => expect(screen.getByRole('heading', { level: 3, name: 'Нобелівські лауреати' })).toBeTruthy())
    expect(screen.getByRole('button', { name: 'Відкрити книгу: Старий і море' })).toBeTruthy()
  })

  it('Виконавці shows the carried book counts; a row opens the person page', async () => {
    const user = userEvent.setup()
    const openSpy = vi.spyOn(window, 'open').mockImplementation(() => null)
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />)
    await waitFor(() => expect(screen.getByRole('button', { name: 'Виконавці' })).toBeTruthy())
    await user.click(screen.getByRole('button', { name: 'Виконавці' }))

    await waitFor(() => expect(screen.getByRole('heading', { level: 2, name: /Виконавці/ })).toBeTruthy())
    // Same async count as ТОП 100: the title renders first, the people count
    // only after useFourreadSection returns.
    await waitFor(() => expect(screen.getByRole('heading', { level: 2, name: /· 2$/ })).toBeTruthy())
    const row = screen.getByRole('button', { name: 'Відкрити сторінку: Ада Роговцева' })
    expect(row.textContent).toContain('23 книги')
    expect(screen.getByRole('button', { name: 'Відкрити сторінку: Аліна Лукащук' }).textContent).toContain('1 книга')
    await user.click(row)
    expect(openSpy).toHaveBeenCalledWith('https://4read.org/xfsearch/chitaet/Ада Роговцева/', '_blank', 'noopener')
  })

  it('a failing index fetch shows an error with retry, and retry reloads the index (AC-1)', async () => {
    const user = userEvent.setup()
    let authorsAttempts = 0
    vi.mocked(api.catalog).mockImplementation(async (_source, url) => {
      if (url === undefined) return fourreadHome
      if (url.endsWith('/avtors.html')) {
        authorsAttempts++
        return authorsAttempts === 1 ? null : authors
      }
      return null
    })
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />)
    await waitFor(() => expect(screen.getByRole('button', { name: 'Автори' })).toBeTruthy())
    await user.click(screen.getByRole('button', { name: 'Автори' }))

    // A failed fetch without a snapshot is an error with a retry action —
    // never the waiting text that promised the list would appear (ADR-0014).
    await waitFor(() => expect(screen.getByText('Не вдалося завантажити список.')).toBeTruthy())
    expect(screen.queryByText('Список з’явиться після завантаження каталогу.')).toBeNull()
    // No fabricated count on a failed index.
    expect(screen.getByRole('heading', { level: 2, name: /Автори/ }).textContent).not.toContain('·')

    await user.click(screen.getByRole('button', { name: 'Спробувати ще раз' }))
    await waitFor(() => expect(screen.getByRole('button', { name: 'Відкрити сторінку: Леся Українка' })).toBeTruthy())
    expect(authorsAttempts).toBeGreaterThanOrEqual(2)
  })

  it('a failing Серії fetch shows its error with retry, and a repeated failure shows it again (AC-1)', async () => {
    const user = userEvent.setup()
    let attempts = 0
    vi.mocked(api.catalog).mockImplementation(async () => { attempts++; return null })
    render(<SeriesIndexPanel onBack={vi.fn()} onOpenSeries={vi.fn()} />)

    await waitFor(() => expect(screen.getByText('Не вдалося завантажити серії.')).toBeTruthy())
    expect(screen.queryByText('Серії з’являться після завантаження каталогу.')).toBeNull()
    await user.click(screen.getByRole('button', { name: 'Спробувати ще раз' }))
    await waitFor(() => expect(screen.getByRole('button', { name: 'Спробувати ще раз' })).toBeTruthy())
    expect(screen.getByText('Не вдалося завантажити серії.')).toBeTruthy()
    expect(attempts).toBeGreaterThanOrEqual(2)
  })

  it('a failing ТОП 100 fetch shows its error with retry, not the waiting text (AC-1)', async () => {
    vi.mocked(api.catalog).mockResolvedValue(null)
    render(<Top100IndexPanel onBack={vi.fn()} onOpenBook={vi.fn()} />)

    await waitFor(() => expect(screen.getByText('Не вдалося завантажити ТОП 100.')).toBeTruthy())
    expect(screen.queryByText('ТОП 100 з’явиться після завантаження каталогу.')).toBeNull()
    expect(screen.getByRole('button', { name: 'Спробувати ще раз' })).toBeTruthy()
  })

  it('a successful empty Серії section stays the honest empty state, no retry (AC-2)', async () => {
    const empty: ParsedCatalog = { sections: [{ id: 'series', title: 'Цикли', cards: [] }] }
    vi.mocked(api.catalog).mockResolvedValue(empty)
    render(<SeriesIndexPanel onBack={vi.fn()} onOpenSeries={vi.fn()} />)

    await waitFor(() => expect(screen.getByText('Серії з’являться після завантаження каталогу.')).toBeTruthy())
    expect(screen.queryByText('Не вдалося завантажити серії.')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Спробувати ще раз' })).toBeNull()
  })

  it('a successful empty ТОП 100 section stays the honest empty state, no retry (AC-2)', async () => {
    const empty: ParsedCatalog = { sections: [{ id: 'top100', title: 'ТОП 100', cards: [] }] }
    vi.mocked(api.catalog).mockResolvedValue(empty)
    render(<Top100IndexPanel onBack={vi.fn()} onOpenBook={vi.fn()} />)

    await waitFor(() => expect(screen.getByText('ТОП 100 з’явиться після завантаження каталогу.')).toBeTruthy())
    expect(screen.queryByText('Не вдалося завантажити ТОП 100.')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Спробувати ще раз' })).toBeNull()
  })

  it('a successful empty Виконавці section stays the honest empty state, no retry (AC-2)', async () => {
    const empty: ParsedCatalog = { sections: [{ id: 'people', title: 'Виконавці', cards: [] }] }
    vi.mocked(api.catalog).mockResolvedValue(empty)
    render(<PeopleIndexPanel kind="performers" onBack={vi.fn()} onOpenPerson={vi.fn()} />)

    await waitFor(() => expect(screen.getByText('Список з’явиться після завантаження каталогу.')).toBeTruthy())
    expect(screen.queryByText('Не вдалося завантажити список.')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Спробувати ще раз' })).toBeNull()
  })

  it('a failing fetch with a stale snapshot still shows the snapshot, no error (AC-1)', async () => {
    // Seed a stale (>24h catalog TTL) warm entry directly: writeWarm always
    // stamps now, so the stale snapshot is written through IndexedDB.
    const key = warmKey('catalog', 'fourread', 'top100')
    await new Promise<void>((resolve) => {
      const request = indexedDB.open('slukhayka-warm-cache', 1)
      request.onupgradeneeded = () => {
        if (!request.result.objectStoreNames.contains('responses')) {
          request.result.createObjectStore('responses', { keyPath: 'key' })
        }
      }
      request.onsuccess = () => {
        const db = request.result
        const tx = db.transaction('responses', 'readwrite')
        tx.objectStore('responses').put({ key, value: top100, savedAt: Date.now() - 49 * 60 * 60 * 1000 })
        tx.oncomplete = () => { db.close(); resolve() }
        tx.onerror = () => { db.close(); resolve() }
      }
      request.onerror = () => resolve()
    })
    vi.mocked(api.catalog).mockResolvedValue(null)
    render(<Top100IndexPanel onBack={vi.fn()} onOpenBook={vi.fn()} />)

    await waitFor(() => expect(screen.getByRole('button', { name: /Відкрити книгу: Чорти/ })).toBeTruthy())
    expect(screen.queryByText('Не вдалося завантажити ТОП 100.')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Спробувати ще раз' })).toBeNull()
  })

  it('back returns focus to the chip that opened the index', async () => {
    const user = userEvent.setup()
    render(<Catalog onOpenBook={vi.fn()} onPlay={vi.fn(async () => true)} />)
    await waitFor(() => expect(screen.getByRole('button', { name: 'ТОП 100' })).toBeTruthy())
    await user.click(screen.getByRole('button', { name: 'ТОП 100' }))
    await waitFor(() => expect(screen.getByRole('button', { name: '← Назад' })).toBeTruthy())
    await user.click(screen.getByRole('button', { name: '← Назад' }))
    await waitFor(() => expect(document.activeElement?.textContent).toContain('ТОП 100'))
  })
})