/**
 * #1790 (slk-20261129-ae6631) — the ONE byte-size formatter: units and
 * decimal separator follow the App Locale (AC-1), and this module stays the
 * only home of the Ukrainian unit literals (AC-2) so an EN listener can never
 * meet «1,5 МБ» again (AC-4).
 */
import { readdirSync, readFileSync } from 'node:fs'
import { dirname, join, relative } from 'node:path'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'
import { formatBytes } from './format'

describe('formatBytes — units follow the App Locale (AC-1)', () => {
  it('renders English units and a period for en', () => {
    expect(formatBytes(0, 'en')).toBe('0 B')
    expect(formatBytes(512, 'en')).toBe('512 B')
    expect(formatBytes(1536, 'en')).toBe('1.5 KB')
    expect(formatBytes(1_048_576, 'en')).toBe('1 MB')
    expect(formatBytes(350 * 1024 * 1024, 'en')).toBe('350 MB')
    expect(formatBytes(2.3 * 1024 * 1024 * 1024, 'en')).toBe('2.3 GB')
  })

  it('renders Ukrainian units and a comma for uk', () => {
    expect(formatBytes(0, 'uk')).toBe('0 Б')
    expect(formatBytes(512, 'uk')).toBe('512 Б')
    expect(formatBytes(1536, 'uk')).toBe('1,5 КБ')
    expect(formatBytes(1_048_576, 'uk')).toBe('1 МБ')
    expect(formatBytes(350 * 1024 * 1024, 'uk')).toBe('350 МБ')
    expect(formatBytes(2.3 * 1024 * 1024 * 1024, 'uk')).toBe('2,3 ГБ')
  })

  it('climbs the whole ladder in both locales', () => {
    const bytes = [0, 1023, 1024, 1024 ** 2, 1024 ** 3]
    expect(bytes.map((value) => formatBytes(value, 'en'))).toEqual(['0 B', '1023 B', '1 KB', '1 MB', '1 GB'])
    expect(bytes.map((value) => formatBytes(value, 'uk'))).toEqual(['0 Б', '1023 Б', '1 КБ', '1 МБ', '1 ГБ'])
  })

  it('degrades dirty values to the honest zero, never a fabricated size (AC-3)', () => {
    for (const dirty of [Number.NaN, Number.POSITIVE_INFINITY, Number.NEGATIVE_INFINITY, -1]) {
      expect(formatBytes(dirty, 'en')).toBe('0 B')
      expect(formatBytes(dirty, 'uk')).toBe('0 Б')
    }
  })
})

describe('formatBytes — the EN output is Cyrillic-free (AC-4)', () => {
  it('renders no Ukrainian literal under en', () => {
    const cyrillic = /[А-Яа-яІіЇїЄєҐґ]/
    for (const bytes of [0, 512, 1536, 1_048_576, 350 * 1024 * 1024, 2.3 * 1024 * 1024 * 1024]) {
      expect(formatBytes(bytes, 'en')).not.toMatch(cyrillic)
    }
  })
})

describe('formatBytes — one rule in the client (AC-2)', () => {
  const SRC = join(dirname(fileURLToPath(import.meta.url)), '..')

  function sources(dir: string): string[] {
    const files: string[] = []
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const path = join(dir, entry.name)
      if (entry.isDirectory()) files.push(...sources(path))
      else if (/\.tsx?$/.test(entry.name) && !/\.test\.tsx?$/.test(entry.name)) files.push(path)
    }
    return files
  }

  it('keeps the Ukrainian unit literals in this formatter alone', () => {
    // A second formatter (the defect of #1790) trips this: unit literals may
    // live only in `i18n/format.ts` and in tests, never in a screen or model.
    const unitLiteral = /(['"])(?:[КМГ]?Б)\1/
    const offenders = sources(SRC)
      .filter((file) => relative(SRC, file) !== join('i18n', 'format.ts'))
      .filter((file) => unitLiteral.test(readFileSync(file, 'utf8')))
      .map((file) => relative(SRC, file))
    expect(offenders).toEqual([])
  })
})
