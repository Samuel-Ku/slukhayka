// Node 22.18+ from the repository root:
// node --expose-gc web/scripts/bench-library.mjs 50 1000 5000 10000
import { getHeapStatistics } from 'node:v8'
import { buildLibraryViews } from '../src/ui/libraryModel.ts'

const median = values => values.sort((a, b) => a - b)[Math.floor(values.length / 2)]
const sizes = process.argv.slice(2).map(Number)
if (!global.gc || !sizes.length || sizes.some(n => !Number.isSafeInteger(n) || n < 1)) {
  throw new Error('node --expose-gc web/scripts/bench-library.mjs 50 1000 5000 10000')
}

for (const n of sizes) {
  const entries = Array.from({ length: n }, (_, i) => ({
    mergeKey: 'книга' + i + '|автор', title: 'Пригоди мандрівника ' + i,
    author: 'Автор Іван ' + i, createdAt: i,
  }))
  const links = entries.map((_, i) => ({
    mergeKey: 'книга' + i + '|автор', editionId: 'e' + i,
    chapterDurations: [600, 600, 600], updatedAt: i,
  }))
  const snapshots = Array.from({ length: n / 2 }, (_, i) => ({
    editionId: 'e' + i, isCompleted: true, chapterIndex: 2,
    positionSeconds: 600, lastPausedAtEpochMs: i,
  }))
  const run = () => buildLibraryViews(entries, links, snapshots)
  run()
  run()
  const times = []
  const heap = []
  for (let i = 0; i < 5; i++) {
    global.gc()
    const before = getHeapStatistics().used_heap_size
    const start = performance.now()
    const views = run()
    times.push(performance.now() - start)
    // Includes uncollected temporaries. This is neither peak nor retained heap.
    heap.push(getHeapStatistics().used_heap_size - before)
    if (views.length !== n || views[0].status !== (n > 1 ? 'completed' : 'new')) {
      throw new Error('Unexpected library result')
    }
  }
  console.log({ n, medianMs: median(times).toFixed(3), medianHeapDeltaBytes: median(heap) })
}
