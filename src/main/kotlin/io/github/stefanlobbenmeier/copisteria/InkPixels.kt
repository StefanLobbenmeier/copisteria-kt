package io.github.stefanlobbenmeier.copisteria

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Pixel-level routines used by the bundled score layout. */
internal object InkPixels {
    fun dark(bytes: ByteArray, floating: Boolean): ByteBuffer {
        val order = ByteOrder.nativeOrder()
        val count = if (floating) bytes.size / Float.SIZE_BYTES else bytes.size
        val output = ByteBuffer.allocateDirect(count)
        if (floating) {
            val values = FloatArray(count)
            ByteBuffer.wrap(bytes).order(order).asFloatBuffer().get(values)
            val sorted = values.sortedArray()
            fun percentile(q: Double): Double {
                val index = (count - 1) * q
                val lower = index.toInt()
                val left = sorted[lower].toDouble()
                val right = sorted[(lower + 1).coerceAtMost(count - 1)].toDouble()
                return left + (right - left) * (index - lower)
            }
            val paper = percentile(0.5)
            val threshold = paper - 0.35 * maxOf(1.0, paper - percentile(0.01))
            for (value in values) output.put(if (value < threshold) 1 else 0)
        } else {
            val histogram = IntArray(256)
            for (value in bytes) histogram[value.toInt() and 255]++
            val paper = StaffProfile.percentile(histogram, count, 0.5)
            val threshold = paper - 0.35 * maxOf(1.0, paper - StaffProfile.percentile(histogram, count, 0.01))
            for (value in bytes) output.put(if ((value.toInt() and 255) < threshold) 1 else 0)
        }
        output.flip()
        return output
    }

    fun paperProfiles(mask: ByteArray, width: Int, height: Int, x0: Int, y0: Int, x1: Int, y1: Int): ByteBuffer {
        val cols = IntArray(width)
        val rows = IntArray(height)
        for (y in y0 until y1) {
            for (x in 0 until width) cols[x] += mask[y * width + x].toInt()
        }
        for (y in 0 until height) {
            var sum = 0
            for (x in x0 until x1) sum += mask[y * width + x].toInt()
            rows[y] = sum
        }
        val data = ByteBuffer.allocateDirect((width + height) * Double.SIZE_BYTES).order(ByteOrder.nativeOrder())
        val values = data.asDoubleBuffer()
        val colExtent = maxOf(1, y1 - y0).toDouble()
        val rowExtent = maxOf(1, x1 - x0).toDouble()
        for (count in cols) values.put(1 - count / colExtent)
        for (count in rows) values.put(1 - count / rowExtent)
        return data
    }
}
