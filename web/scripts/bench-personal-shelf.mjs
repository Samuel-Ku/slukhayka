// Node 22.18+ з кореня репозиторію:
// node --expose-gc web/scripts/bench-personal-shelf.mjs
// Для порівняння передай шлях до попередньої версії personalization.ts.
import { deepStrictEqual } from 'node:assert'
import { pathToFileURL } from 'node:url'
import { getHeapStatistics } from 'node:v8'
import * as current from '../src/recommend/personalization.ts'

const previous = process.argv[2] && await import(pathToFileURL(process.argv[2]))
const median = values => values.sort((a, b) => a - b)[Math.floor(values.length / 2)]
const heap = () => getHeapStatistics().used_heap_size
const item = i => ({
  mergeKey: 'книга' + i + '|автор', title: 'Пригоди мандрівника ' + i,
  author: 'Автор Іван ' + i, createdAt: i,
})

function measure(label, run) {
  const expected = run()
  if (!expected.length) throw Error('Порожня полиця')
  run()
  const times = []
  const bytes = []
  for (let i = 0; i < 5; i++) {
    global.gc()
    const before = heap()
    const start = performance.now()
    const picks = run()
    times.push(performance.now() - start)
    bytes.push(heap() - before)
    deepStrictEqual(picks, expected)
  }
  // Різниця до й одразу після виклику залежить від GC. Це не пік.
  console.log(label, median(times).toFixed(3), 'мс, Δ V8', median(bytes), 'Б')
  return expected
}

for (const [n, s] of [[50, 5], [200, 100], [500, 500]]) {
  const works = Array.from({ length: n }, (_, i) => ({ ...item(i + s), genres: [], inLibrary: false }))
  const views = Array.from({ length: s }, (_, i) => ({ ...item(i), status: 'completed' }))
  const prefs = { hiddenWorks: new Set(), hiddenAuthors: new Set(), reduceSimilar: new Set() }
  const byKey = new Map(views.map(v => [v.mergeKey, v]))
  const run = api => () => api.rankPersonalShelf(works, api.signalsOf(views), prefs, byKey, 10000)
  const before = previous && measure(`${n} × ${s} до`, run(previous))
  const after = measure(`${n} × ${s} зараз`, run(current))
  if (previous) deepStrictEqual(after, before)
}
