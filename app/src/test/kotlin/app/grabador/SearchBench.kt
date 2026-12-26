package app.grabador

import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1,000 Spanish transcripts of call length; query time p50/p95 and 10 known answers with and without accents. */
class SearchBench {
    private val words = ("hola buenas tardes te llamo por lo del pedido la factura del agua el contrato mañana a las cinco " +
        "vale perfecto entonces quedamos así gracias un saludo bueno pues nada ya te digo que el lunes no puedo porque tengo " +
        "trabajo y el martes tampoco mejor el miércoles por la tarde si te viene bien me dices algo la reunión del banco " +
        "la tarjeta el seguro del coche la cita con el médico el pediatra la farmacia el ayuntamiento el padrón el alquiler").split(" ")

    private val known = listOf(
        "taller de cerámica" to "taller ceramica", "renovación del DNI" to "renovacion dni", "inspección técnica" to "INSPECCIÓN técnica",
        "camión de la mudanza" to "camion mudanza", "garantía de la lavadora" to "garantia lavadora", "Clara firmó el recibo" to "clara firmo recibo",
        "el electricista Ión" to "electricista ion", "cuota de autónomos" to "cuota autonomos", "año próximo en Valencia" to "ano proximo valencia",
        "el código postal 28999" to "codigo postal 28999",
    )

    /** Processor time of this thread, so a busy machine does not count; by name, because Android's own classes, which the tests compile against, have no such package. */
    private val threads = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
    private val cpuTime = Class.forName("java.lang.management.ThreadMXBean").getMethod("getCurrentThreadCpuTime")
    private fun cpu() = cpuTime.invoke(threads) as Long

    @Test fun thousandTextsUnder50ms() {
        val rnd = Random(7)
        val targets = mutableMapOf<String, String>()
        Index().let { idx ->
            for (i in 0 until 1000) {
                val name = "2026-%02d-%02d_10-00-00_+346%08d_entrante_%012x".format(1 + i % 12, 1 + i % 28, i, 0xa00000000000L + i)
                val body = StringBuilder((1..450).joinToString(" ") { words[rnd.nextInt(words.size)] }) // ~3 min of speech
                if (i % 100 == 7) known[i / 100].let { (phrase, _) -> body.insert(body.length / 2, " $phrase "); targets[phrase] = name }
                idx.put(name, body.toString())
            }
            val queries = (1..300).map { listOf(words[rnd.nextInt(words.size)], words[rnd.nextInt(words.size)]).joinToString(" ") } + known.map { it.second }
            repeat(20) { idx.search(queries[it]) } // warm-up
            val ms = queries.map { q -> val t = cpu(); idx.search(q); (cpu() - t) / 1e6 }.sorted()
            val p50 = ms[ms.size / 2]; val p95 = ms[(ms.size * 95) / 100]
            val lines = mutableListOf("texts=1000 queries=${ms.size} p50=%.2f ms p95=%.2f ms max=%.2f ms".format(p50, p95, ms.last()))
            for ((phrase, q) in known) {
                for (query in listOf(q, phrase)) {
                    val top = idx.search(query).firstOrNull()?.name
                    lines += "${if (top == targets[phrase]) "OK " else "BAD"} \"$query\" -> ${top?.takeLast(12)}"
                    assertEquals(query, targets[phrase], top)
                }
            }
            File(System.getenv("BENCH_OUT") ?: "build/search-bench.txt").apply { parentFile?.mkdirs() }.writeText(lines.joinToString("\n") + "\n")
            println(lines.joinToString("\n"))
            assertTrue("p95 $p95 ms", p95 <= 50.0)
        }
    }

    /** 2,000 texts of 5,000 characters read from their files, as on a phone with years of calls: what the search keeps in memory, the first search and the next ones. */
    @Test fun twoThousandTextsStayInAFewMegabytes() {
        val dir = Files.createTempDirectory("bench").toFile()
        val rnd = Random(3)
        try {
            for (i in 0 until 2000) File(dir, "2026-%02d-%02d_10-00-00_+346%08d_entrante_%012x.txt".format(1 + i % 12, 1 + i % 28, i, 0xa00000000000L + i))
                .writeText(generateSequence { words[rnd.nextInt(words.size)] }.chunked(14).withIndex().map { (n, w) -> "[%02d:%02d] Ana: %s".format(n / 12, n % 12 * 5, w.joinToString(" ")) }.take(62).joinToString("\n"))
            fun used() = Runtime.getRuntime().let { r -> repeat(3) { System.gc() }; r.totalMemory() - r.freeMemory() }
            val before = used()
            val idx = Index(dir)
            fun ms(q: String) = System.nanoTime().let { t -> idx.search(q); (System.nanoTime() - t) / 1e6 }
            val first = ms("factura agua")
            val mb = (used() - before) / 1e6
            repeat(20) { ms("martes tampoco") }
            val all = (1..200).map { ms("${words[rnd.nextInt(words.size)]} ${words[rnd.nextInt(words.size)]}") }.sorted()
            val line = "texts=2000 bytes=${dir.listFiles()!!.sumOf { it.length() }} memory=%.1f MB first=%.0f ms p50=%.2f ms p95=%.2f ms".format(mb, first, all[100], all[190])
            File("build/search-memory.txt").apply { parentFile?.mkdirs() }.writeText(line + "\n"); println(line)
            assertEquals(50, idx.search("a").size)
            assertTrue(line, mb < 40)
        } finally { dir.deleteRecursively() }
    }
}
