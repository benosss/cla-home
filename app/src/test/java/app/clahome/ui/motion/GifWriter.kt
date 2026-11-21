package app.clahome.ui.motion

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * A small animated-GIF89a writer for the motion recordings (the unit-test classpath has no java.awt/javax.imageio).
 * One global 256-colour palette by median cut over all frames (the frames of a moment share their colours), nearest
 * colour per pixel through a 15-bit lookup, the standard GIF LZW coder, and the NETSCAPE2.0 loop extension.
 */
internal object GifWriter {

    /** Writes [frames] (ARGB pixels, [width] x [height] each) with per-frame delays in hundredths of a second. */
    fun write(file: File, frames: List<IntArray>, width: Int, height: Int, delaysCs: (Int) -> Int, loop: Boolean = true) {
        require(frames.isNotEmpty())
        val palette = medianCut(frames)
        val lut = nearestLut(palette)
        val out = ByteArrayOutputStream()
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        short(out, width)
        short(out, height)
        out.write(0xF7) // global colour table, 8-bit colour resolution, 256 entries
        out.write(0)
        out.write(0)
        for (c in palette) {
            out.write((c shr 16) and 0xFF)
            out.write((c shr 8) and 0xFF)
            out.write(c and 0xFF)
        }
        if (loop) {
            out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
            out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
            out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))
        }
        frames.forEachIndexed { i, px ->
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x04)) // graphic control: disposal "do not dispose"
            short(out, delaysCs(i))
            out.write(0)
            out.write(0)
            out.write(0x2C)
            short(out, 0)
            short(out, 0)
            short(out, width)
            short(out, height)
            out.write(0)
            val indices = ByteArray(px.size) { k -> lut[rgb15(px[k])] }
            out.write(8)
            Lzw(out).encode(indices)
        }
        out.write(0x3B)
        file.writeBytes(out.toByteArray())
    }

    private fun short(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v shr 8) and 0xFF)
    }

    private fun rgb15(argb: Int): Int = ((argb shr 19) and 0x1F shl 10) or ((argb shr 11) and 0x1F shl 5) or ((argb shr 3) and 0x1F)

    /** 256 colours (RGB ints) by median cut over a 15-bit histogram of every frame. */
    private fun medianCut(frames: List<IntArray>): IntArray {
        val hist = IntArray(1 shl 15)
        frames.forEach { px -> px.forEach { hist[rgb15(it)]++ } }
        val colours = (0 until hist.size).filter { hist[it] > 0 }.toIntArray()
        var boxes = mutableListOf(colours)
        while (boxes.size < 256) {
            val i = boxes.indices.filter { boxes[it].size > 1 }.maxByOrNull { range(boxes[it]) } ?: break
            val box = boxes.removeAt(i)
            val ch = widestChannel(box)
            val sorted = box.sortedBy { channel(it, ch) }
            // Split at the weighted median.
            val total = sorted.sumOf { hist[it].toLong() }
            var acc = 0L
            var cut = 1
            for (k in sorted.indices) {
                acc += hist[sorted[k]]
                if (acc * 2 >= total) {
                    cut = (k + 1).coerceIn(1, sorted.size - 1)
                    break
                }
            }
            boxes.add(sorted.subList(0, cut).toIntArray())
            boxes.add(sorted.subList(cut, sorted.size).toIntArray())
        }
        val out = IntArray(256)
        boxes.forEachIndexed { b, box ->
            var r = 0L
            var g = 0L
            var bl = 0L
            var n = 0L
            box.forEach { c ->
                val w = hist[c].toLong()
                r += ((c shr 10) and 0x1F) * w
                g += ((c shr 5) and 0x1F) * w
                bl += (c and 0x1F) * w
                n += w
            }
            out[b] = (expand(r / n) shl 16) or (expand(g / n) shl 8) or expand(bl / n)
        }
        return out
    }

    private fun expand(v5: Long): Int = ((v5 * 255 + 15) / 31).toInt()
    private fun channel(c: Int, ch: Int) = (c shr (10 - 5 * ch)) and 0x1F
    private fun widestChannel(box: IntArray): Int = (0..2).maxBy { ch -> box.maxOf { channel(it, ch) } - box.minOf { channel(it, ch) } }
    private fun range(box: IntArray): Int = (0..2).maxOf { ch -> box.maxOf { channel(it, ch) } - box.minOf { channel(it, ch) } }

    private fun nearestLut(palette: IntArray): ByteArray = ByteArray(1 shl 15) { c ->
        val r = expand(((c shr 10) and 0x1F).toLong())
        val g = expand(((c shr 5) and 0x1F).toLong())
        val b = expand((c and 0x1F).toLong())
        var best = 0
        var bestD = Int.MAX_VALUE
        for (i in palette.indices) {
            val p = palette[i]
            val dr = r - ((p shr 16) and 0xFF)
            val dg = g - ((p shr 8) and 0xFF)
            val db = b - (p and 0xFF)
            val d = 3 * dr * dr + 4 * dg * dg + 2 * db * db
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        best.toByte()
    }

    /** GIF's variable-length LZW with 8-bit pixels, written as 255-byte sub-blocks. */
    private class Lzw(private val out: ByteArrayOutputStream) {
        private val clear = 256
        private val eoi = 257
        private var bits = 9
        private var maxCode = (1 shl bits) - 1
        private var free = clear + 2
        private var clearFlag = false
        private var acc = 0
        private var accBits = 0
        private val block = ByteArray(255)
        private var blockLen = 0
        private val table = HashMap<Int, Int>()

        fun encode(px: ByteArray) {
            output(clear)
            var ent = px[0].toInt() and 0xFF
            for (k in 1 until px.size) {
                val c = px[k].toInt() and 0xFF
                val key = (c shl 12) or ent
                val hit = table[key]
                if (hit != null) {
                    ent = hit
                    continue
                }
                output(ent)
                ent = c
                if (free < MAX_CODES) {
                    table[key] = free++
                } else {
                    table.clear()
                    free = clear + 2
                    clearFlag = true
                    output(clear)
                }
            }
            output(ent)
            output(eoi)
            flushBlock()
            out.write(0)
        }

        private fun output(code: Int) {
            acc = acc or (code shl accBits)
            accBits += bits
            while (accBits >= 8) {
                byte(acc and 0xFF)
                acc = acc ushr 8
                accBits -= 8
            }
            if (free > maxCode || clearFlag) {
                if (clearFlag) {
                    bits = 9
                    maxCode = (1 shl bits) - 1
                    clearFlag = false
                } else {
                    bits++
                    maxCode = if (bits == 12) MAX_CODES else (1 shl bits) - 1
                }
            }
            if (code == eoi) {
                while (accBits > 0) {
                    byte(acc and 0xFF)
                    acc = acc ushr 8
                    accBits -= 8
                }
            }
        }

        private fun byte(b: Int) {
            block[blockLen++] = b.toByte()
            if (blockLen == 255) flushBlock()
        }

        private fun flushBlock() {
            if (blockLen == 0) return
            out.write(blockLen)
            out.write(block, 0, blockLen)
            blockLen = 0
        }

        companion object {
            const val MAX_CODES = 4096
        }
    }
}
