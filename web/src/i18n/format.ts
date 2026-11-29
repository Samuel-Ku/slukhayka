/**
 * #1790 (slk-20261129-ae6631) — the ONE human byte-size formatter of the Web
 * Client, and the only place its unit literals live.
 *
 * A byte size is a user-visible string, so it follows the App Locale like
 * every other chrome string (ADR-0029 and the web-parity rule «Кожен
 * user-visible рядок — через словник; новий хардкод = дефект»): `en` prints
 * B/KB/MB/GB with a period, `uk` prints Б/КБ/МБ/ГБ with a decimal comma. The
 * storage direction and the delete confirmation both call this rule, so the
 * same size can never render two ways inside one client.
 *
 * Honesty (ADR-0014/0022): zero, negatives and dirty values (NaN, Infinity)
 * never invent a size — they degrade to the honest zero of the locale.
 */
import type { UiLocale } from './strings'

/** Index 0 is the byte; each next step is 1024 of the previous. */
const UK_UNITS = ['Б', 'КБ', 'МБ', 'ГБ'] as const
const EN_UNITS = ['B', 'KB', 'MB', 'GB'] as const

/**
 * «2,3 ГБ» / «350 МБ» / «1.5 KB» — a human byte size in the App Locale.
 * Below ten the value keeps one decimal («1,5 МБ»); from ten up it is a
 * whole number («350 МБ»).
 */
export function formatBytes(bytes: number, locale: UiLocale): string {
  const units = locale === 'en' ? EN_UNITS : UK_UNITS
  const value = Number.isFinite(bytes) && bytes > 0 ? bytes : 0
  let amount = value
  let unit: string = units[0]
  for (const next of units.slice(1)) {
    if (amount < 1024) break
    amount /= 1024
    unit = next
  }
  const rounded = amount >= 10 ? Math.round(amount) : Math.round(amount * 10) / 10
  const text = String(rounded)
  return `${locale === 'uk' ? text.replace('.', ',') : text} ${unit}`
}
