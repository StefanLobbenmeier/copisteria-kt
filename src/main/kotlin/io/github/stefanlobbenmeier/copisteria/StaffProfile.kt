package io.github.stefanlobbenmeier.copisteria

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor

/** Models the ink runs used by the Copisteria staff finder. */
internal object StaffProfile {
    fun compute(gray: ByteArray, width: Int, height: Int, gap: Int, minRun: Int, paperTolerance: Double): ByteBuffer {
        val histogram = IntArray(256)
        for (value in gray) histogram[value.toInt() and 255]++
        val threshold = if (paperTolerance != 0.0) {
            val paper = percentile(histogram, gray.size, 0.5)
            val ink = percentile(histogram, gray.size, 0.01)
            minOf(otsu(histogram, gray.size), ceil(paper - paperTolerance * maxOf(1.0, paper - ink)).toInt())
        } else otsu(histogram, gray.size)
        val profiles = ByteBuffer.allocateDirect(3 * height * Double.SIZE_BYTES).order(ByteOrder.nativeOrder())
        val data = profiles.asDoubleBuffer()
        val row = BooleanArray(width)
        for (y in 0 until height) {
            var previous = -1
            for (x in 0 until width) {
                row[x] = (gray[y * width + x].toInt() and 255) < threshold
                if (!row[x]) continue
                if (previous >= 0 && x - previous in 2..(gap + 1)) row.fill(true, previous + 1, x)
                // For wider gaps, only pixels within the closing distance of both endpoints are filled.
                if (previous >= 0 && x - previous in (gap + 2)..(2 * gap)) {
                    row.fill(true, x - gap, previous + gap + 1)
                }
                previous = x
            }
            var x = 0
            var count = 0
            var first = width
            var end = 0
            while (x < width) {
                if (!row[x]) {
                    x++
                    continue
                }
                val start = x
                while (x < width && row[x]) x++
                if (x - start >= minRun) {
                    count += x - start
                    first = minOf(first, start)
                    end = x
                }
            }
            data.put(y, count.toDouble() / width)
            data.put(height + y, first.toDouble())
            data.put(2 * height + y, end.toDouble())
        }
        return profiles
    }

    private fun otsu(histogram: IntArray, total: Int): Int {
        val sum = histogram.indices.sumOf { histogram[it].toDouble() * it }
        var weight = 0
        var moment = 0.0
        var best = Double.NEGATIVE_INFINITY
        var threshold = 0
        for (i in 0..254) {
            weight += histogram[i]
            moment += histogram[i].toDouble() * i
            val lower = moment / maxOf(weight, 1)
            val upper = (sum - moment) / maxOf(total - weight - histogram[i + 1], 1)
            val distance = lower - upper
            val between = weight.toDouble() * (total - weight) * (distance * distance)
            if (between > best) {
                best = between
                threshold = i
            }
        }
        return threshold
    }

    fun percentile(histogram: IntArray, count: Int, ratio: Double): Double {
        val position = (count - 1) * ratio
        val lower = floor(position).toInt()
        fun sample(index: Int): Int {
            var cumulative = 0
            for (value in histogram.indices) {
                cumulative += histogram[value]
                if (cumulative > index) return value
            }
            return 255
        }
        val first = sample(lower)
        return first + (sample(minOf(count - 1, lower + 1)) - first) * (position - lower)
    }
}
