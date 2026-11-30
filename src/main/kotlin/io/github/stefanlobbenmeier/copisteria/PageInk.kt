package io.github.stefanlobbenmeier.copisteria

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.round

// Page ink operations adapted from Copisteria and MusicOCR. See NOTICE.
internal class PageInk(val width: Int, val height: Int, private val pixels: ByteArray) {
    val levels: ByteArray by lazy { unframe(pixels, false) }
    val mask: ByteArray by lazy { dark(unframe(levels, false), false) }
    private val paleThreshold: Double by lazy {
        val histogram = IntArray(256)
        for (pixel in levels) histogram[pixel.toInt() and 255]++
        val paper = StaffProfile.percentile(histogram, pixels.size, 0.5)
        val dark = StaffProfile.percentile(histogram, pixels.size, 0.01)
        paper - 0.12 * maxOf(1.0, paper - dark)
    }

    fun cleaned(): ByteArray {
        val smallWidth = (width + 3) / 4
        val smallHeight = (height + 3) / 4
        val window = maxOf(15, minOf(width, height) / 30) or 1
        val size = maxOf(3, window / 4)
        var background = FloatArray(smallWidth * smallHeight) { index ->
            val y = index / smallWidth * 4
            val x = index % smallWidth * 4
            (levels[y * width + x].toInt() and 255).toFloat()
        }
        for (filter in Filter.entries) {
            val origin = if (filter == Filter.MAX && size % 2 == 0) -1 else 0
            background = filter(background, smallWidth, smallHeight, true, size, origin, filter)
            background = filter(background, smallWidth, smallHeight, false, size, origin, filter)
        }
        val flat = ByteBuffer.allocate(pixels.size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        val gray = levels
        val values = flat.asFloatBuffer()
        for (y in 0 until height) for (x in 0 until width) {
            val paper = maxOf(background[(y / 4) * smallWidth + x / 4], 1f)
            val ratio = (gray[y * width + x].toInt() and 255).toFloat() / paper
            values.put((ratio * 255f).coerceIn(0f, 255f))
        }
        val ink = dark(unframe(flat.array(), true), true)
        return ByteArray(ink.size) { if (ink[it] == 0.toByte()) 255.toByte() else 0 }
    }

    fun run(x: Double, top: Double, bottom: Double, reach: Int = 2): Double {
        val from = maxOf(0, round(top).toInt())
        val to = minOf(height, round(bottom).toInt())
        if (to - from < 2) return 1.0
        val column = round(x).toInt()
        val left = maxOf(0, column - reach)
        val right = minOf(width, column + reach + 1)
        if (right <= left) return 0.0
        val ink = mask
        var hits = 0
        for (y in from until to) {
            for (xx in left until right) {
                if (ink[y * width + xx] == 0.toByte()) continue
                hits++
                break
            }
        }
        return hits.toDouble() / (to - from)
    }

    fun columnMeans(top: Int, bottom: Int, left: Int, right: Int): DoubleArray {
        val coverage = DoubleArray(right - left)
        val ink = mask
        for (y in top until bottom) for (x in left until right) {
            coverage[x - left] += ink[y * width + x].toDouble()
        }
        for (i in coverage.indices) coverage[i] /= (bottom - top).toDouble()
        return coverage
    }

    fun paleLine(left: Int, right: Int, top: Double, bottom: Double, space: Double): Double {
        val from = maxOf(0, round(top).toInt())
        val to = minOf(height, round(bottom).toInt())
        if (to - from < 2) return 0.0
        val away = maxOf(3, round(space).toInt())
        val gray = levels
        val threshold = paleThreshold
        fun run(x0: Int, x1: Int): Double {
            var hits = 0
            for (y in from until to) for (x in maxOf(0, x0) until minOf(width, x1)) {
                if ((gray[y * width + x].toInt() and 255) >= threshold) continue
                hits++
                break
            }
            return hits.toDouble() / (to - from)
        }
        var best = 0.0
        for (x in maxOf(away + 1, left)..minOf(width - away - 1, right)) {
            val coverage = run(x - 1, x + 2)
            if (coverage > best && run(x - away - 1, x - away + 1) < 0.5 &&
                run(x + away - 1, x + away + 1) < 0.5
            ) {
                best = coverage
            }
        }
        return best
    }

    private fun unframe(gray: ByteArray, floating: Boolean): ByteArray {
        val ink = dark(gray, floating)
        var left = 0
        var top = 0
        var right = width
        var bottom = height
        repeat(2) {
            val profile = InkPixels.paperProfiles(ink, width, height, left, top, right, bottom).asDoubleBuffer()
            val (x0, x1) = sheetEdges(DoubleArray(width) { profile[it] })
            val (y0, y1) = sheetEdges(DoubleArray(height) { profile[width + it] })
            left = x0
            right = x1
            top = y0
            bottom = y1
        }
        if (left == 0 && top == 0 && right == width && bottom == height) return gray
        return ByteArray(gray.size).also {
            InkPixels.paintFrame(gray, floating, width, height, left, top, right, bottom).get(it)
        }
    }

    private fun dark(gray: ByteArray, floating: Boolean): ByteArray {
        val buffer = InkPixels.dark(gray, floating)
        return ByteArray(buffer.remaining()).also(buffer::get)
    }

    private fun sheetEdges(paper: DoubleArray): Pair<Int, Int> {
        val size = paper.size
        val middle = paper.copyOfRange(size / 4, 3 * size / 4).sortedArray()
        if (middle.isEmpty()) return 0 to size
        val threshold = (middle[(middle.size - 1) / 2] + middle[middle.size / 2]) / 4
        val sliver = maxOf(2, (0.01 * size).toInt())
        val margin = maxOf(2, round(0.005 * size).toInt())
        fun inward(valueAt: (Int) -> Double): Int {
            var i = 0
            while (i < sliver && i < size && valueAt(i) >= threshold) i++
            if (i == size || valueAt(i) >= threshold) return 0
            while (i < size && valueAt(i) < threshold) i++
            return if (i <= 0.35 * size) i + margin else 0
        }
        val first = inward { paper[it] }
        val last = size - inward { paper[size - 1 - it] }
        return if (last > first) first to last else 0 to size
    }

    private enum class Filter { MAX, MIN, MEAN }

    private fun filter(
        input: FloatArray, width: Int, height: Int, vertical: Boolean, size: Int, origin: Int, filter: Filter,
    ): FloatArray {
        val output = FloatArray(input.size)
        val length = if (vertical) height else width
        val stride = if (vertical) width else 1
        val before = size / 2 + origin
        val samples = DoubleArray(length + size - 1)
        val queue = IntArray(samples.size)
        for (line in 0 until if (vertical) width else height) {
            val offset = if (vertical) line else line * width
            for (i in samples.indices) {
                var index = (i - before).mod(2 * length)
                if (index >= length) index = 2 * length - index - 1
                samples[i] = input[offset + index * stride].toDouble()
            }
            if (filter == Filter.MEAN) {
                var sum = (0 until size).sumOf { samples[it] }
                for (i in 0 until length) {
                    output[offset + i * stride] = (sum / size).toFloat()
                    if (i + size < samples.size) sum += samples[i + size] - samples[i]
                }
                continue
            }
            var first = 0
            var end = 0
            for (i in samples.indices) {
                if (end > first && queue[first] <= i - size) first++
                while (end > first) {
                    val previous = samples[queue[end - 1]]
                    if (if (filter == Filter.MAX) previous > samples[i] else previous < samples[i]) break
                    end--
                }
                queue[end++] = i
                if (i >= size - 1) output[offset + (i - size + 1) * stride] = samples[queue[first]].toFloat()
            }
        }
        return output
    }
}
