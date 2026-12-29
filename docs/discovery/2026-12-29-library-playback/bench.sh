#!/usr/bin/env bash
set -eu
out=$(mktemp -d)
src=app/src/main/java/com/slukhayka/audiobooks
sed -n '1p; /^data class ChapterEntity(/,/^)/p; /^data class PlaybackProgressEntity(/,/^)/p' "$src/data/db/Entities.kt" | sed 's/@PrimaryKey //g' > "$out/Db.kt"
cp "$src/data/listening/BookProgress.kt" "$out/"
git show 905bf710f:"$src/data/listening/BookProgress.kt" | sed 's/package .*listening/package baseline/' > "$out/Old.kt"
cat > "$out/Bench.kt" <<'KT'
import com.slukhayka.audiobooks.data.db.*
import com.slukhayka.audiobooks.data.listening.bookProgress
data class AudiobookEntity(val id:String,val totalDurationSeconds:Long)
data class LibraryBook(val book:AudiobookEntity,val progress:PlaybackProgressEntity?,val cumulativePositionSeconds:Long,val totalDurationSeconds:Long,val hasReadableLocalCopy:Boolean)
KT
git show 905bf710f:"$src/ui/library/LibraryModel.kt" | sed -n '/^fun buildLibraryBooks(/,/^}/p' | sed 's/buildLibraryBooks/oldBuild/;s/= bookProgress(/= baseline.bookProgress(/' >> "$out/Bench.kt"
sed -n '/^fun buildLibraryBooks(/,/^}/p' "$src/ui/library/LibraryModel.kt" >> "$out/Bench.kt"
cat >> "$out/Bench.kt" <<'KT'
val mem = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
@Volatile var retained: Any? = null
fun heap(): Long {
    System.gc()
    return Runtime.getRuntime().run { totalMemory() - freeMemory() }
}
fun main() {
    for ((n,k) in listOf(100 to 50, 2000 to 100)) {
        val books = List(n) { AudiobookEntity("b$it", if (it%5==4) 0 else 300L*k) }
        val rows = books.flatMapIndexed { i,b -> List(k) { j ->
            ChapterEntity("$i-$j", "b$i", j, "chapter $j", if (i%5==4 || j%4==0) 300L+j else 0L)
        } }
        val groups = rows.groupBy { it.bookId }
        val shuffled = rows.shuffled(kotlin.random.Random(42))
        for (pct in listOf(1,100)) {
            val p = List(n*pct/100) { PlaybackProgressEntity("e$it","b$it",k/2,lastListenedAt=1) }
            for (mode in listOf("first","tick","unordered")) {
                val input = if (mode=="unordered") shuffled else rows
                val samples = Array(2) { mutableListOf<Pair<Long,Long>>() }
                val warmup = if (n == 100) 250 else 15
                repeat(warmup + 21) { i ->
                    val progress = p.toMutableList().apply { this[0]=first().copy(currentPositionSeconds=i.toLong()) }
                    val cards = (0..1).map { turn ->
                        val version = (turn+i)%2
                        val m = mem.currentThreadAllocatedBytes
                        val start = mem.currentThreadCpuTime
                        val map = if (version==1 && mode=="tick") groups else input.groupBy { it.bookId }
                        val result = if (version==0) oldBuild(books,progress,map) else buildLibraryBooks(books,progress,map)
                        val ns = mem.currentThreadCpuTime-start
                        val bytes = mem.currentThreadAllocatedBytes-m
                        if (i>=warmup) samples[version].add(ns to bytes)
                        result
                    }
                    check(cards[0]==cards[1])
                }
                samples.forEachIndexed { v,s ->
                    println("$n x $k $pct% $mode v$v cpuNs=${s.map{it.first}.sorted()[10]} bytes=${s.map{it.second}.sorted()[10]}")
                }
            }
        }
        repeat(4) { round ->
            retained = null
            val start = heap()
            retained = List(12) { rows.groupBy { it.bookId } }
            val groupBytes = (heap()-start)/12
            retained = null
            val base = heap()
            retained = List(12) { ArrayList(rows) }
            val flatBytes = (heap()-base)/12
            if (round>0) println("$n x $k groupHeapBytes=$groupBytes flatHeapBytes=$flatBytes")
        }
        retained = null
    }
}
KT
cd "$out"
CP=$(find ~/.gradle/caches/modules-2/files-2.1/ -name "*.jar" | grep -E "/(kotlin-(compiler-embeddable|stdlib|script-runtime|reflect|daemon-embeddable)/2.2.20|kotlinx-coroutines-core-jvm/1.10.2|okio-jvm/3.9.1|annotations/13.0|trove4j|kotlin-reflect/1.6.10)/" | paste -sd:)
nice -n 10 java -XX:ActiveProcessorCount=2 -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -cp "$CP" *.kt -d out && nice -n 10 java -XX:ActiveProcessorCount=2 -Xmx512m -cp "out:$CP" BenchKt
