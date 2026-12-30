package app.grabador

import java.io.OutputStream
import java.nio.ByteBuffer

/** The length of each whole frame of the ADTS stream [aac], its header included. */
internal fun adtsSizes(aac: ByteArray): List<Int> {
    val sizes = ArrayList<Int>()
    var pos = 0
    while (pos + 7 <= aac.size) {
        val n = ((aac[pos + 3].toInt() and 3) shl 11) or ((aac[pos + 4].toInt() and 0xFF) shl 3) or ((aac[pos + 5].toInt() and 0xE0) shr 5)
        if (n < 7) break
        sizes += n; pos += n
    }
    return sizes
}

/**
 * The ADTS stream [aac] as an M4A (ISO 14496-12): the same AAC bytes in a file that says how long it is. Raw ADTS does not, so Gemini guesses the length from the
 * bit rate and stops hearing there (measured 30/12/2026: up to 46 s of a 30-minute piece never heard). Written without a second copy of the audio in memory.
 */
internal class M4a(private val aac: ByteArray) {
    private val sizes = adtsSizes(aac)
    private val head = head()
    val size = head.size + sizes.sumOf { it - 7 }

    fun write(o: OutputStream) {
        o.write(head)
        var at = 0
        for (n in sizes) { o.write(aac, at + 7, n - 7); at += n }
    }

    /** Everything before the first frame: `ftyp`, the index (`moov`) and the header of `mdat`. */
    private fun head(): ByteArray {
        val profile = if (sizes.isEmpty()) 2 else (aac[2].toInt() and 0xFF shr 6) + 1
        val sfi = if (sizes.isEmpty()) 8 else aac[2].toInt() shr 2 and 0xF
        val channels = if (sizes.isEmpty()) 1 else (aac[2].toInt() and 1 shl 2) or (aac[3].toInt() and 0xFF shr 6)
        val rate = ADTS_RATES.getOrElse(sfi) { 16000 }
        val count = sizes.size
        val length = count * 1024 // one AAC frame is 1024 samples; the file's clock is the sample rate
        val matrix = intArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)
        val asc = (profile shl 11) or (sfi shl 7) or (channels shl 3) // AudioSpecificConfig
        val esds = byteArrayOf(3, 25, 0, 1, 0, 4, 17, 0x40, 0x15, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 5, 2, (asc shr 8).toByte(), asc.toByte(), 6, 1, 2)
        fun moov(first: Int) = box("moov",
            box("mvhd", ints(0, 0, 0, rate, length, 0x10000, 0x01000000, 0, 0, *matrix, 0, 0, 0, 0, 0, 0, 2)),
            box("trak",
                box("tkhd", ints(7, 0, 0, 1, 0, length, 0, 0, 0, 0x01000000, *matrix, 0, 0)),
                box("mdia",
                    box("mdhd", ints(0, 0, 0, rate, length, 0x55C40000)),
                    box("hdlr", ints(0, 0), "soun".toByteArray(), ByteArray(13)),
                    box("minf",
                        box("smhd", ints(0, 0)),
                        box("dinf", box("dref", ints(0, 1), box("url ", ints(1)))),
                        box("stbl",
                            box("stsd", ints(0, 1), box("mp4a", ints(0, 1, 0, 0, (channels shl 16) or 16, 0, rate shl 16), box("esds", ints(0), esds))),
                            box("stts", ints(0, 1, count, 1024)),
                            box("stsc", ints(0, 1, 1, count, 1)),
                            box("stsz", ints(0, 0, count, *IntArray(count) { sizes[it] - 7 })),
                            box("stco", ints(0, 1, first)))))))
        val ftyp = box("ftyp", "M4A ".toByteArray(), ints(0), "M4A isommp42".toByteArray())
        val mdat = 8 + sizes.sumOf { it - 7 }
        return ftyp + moov(ftyp.size + moov(0).size + 8) + ints(mdat) + "mdat".toByteArray()
    }

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val n = 8 + parts.sumOf { it.size }
        val b = ByteBuffer.allocate(n).putInt(n).put(type.toByteArray())
        parts.forEach { b.put(it) }
        return b.array()
    }

    private fun ints(vararg v: Int): ByteArray = ByteBuffer.allocate(4 * v.size).also { b -> v.forEach { b.putInt(it) } }.array()
}
