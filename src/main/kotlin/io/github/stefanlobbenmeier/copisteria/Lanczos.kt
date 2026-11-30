package io.github.stefanlobbenmeier.copisteria

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.sin

// Pillow-compatible fixed-point Lanczos resampling, adapted from MusicOCR's image.js.
internal object Lanczos {
    private const val precision = 22
    private const val unity = 1 shl precision

    fun prepare(source: ByteBuffer, width: Int, height: Int, size: Int): ByteBuffer {
        val scale = size.toDouble() / maxOf(width, height)
        val resizedWidth = Math.rint(width * scale).toInt().coerceAtLeast(32)
        val resizedHeight = Math.rint(height * scale).toInt().coerceAtLeast(32)
        val horizontal = coefficients(width, resizedWidth)
        val vertical = coefficients(height, resizedHeight)
        val intermediate = if (width == resizedWidth) null else ByteArray(resizedWidth * height)
        if (intermediate != null) {
            for (y in 0 until height) {
                for (x in 0 until resizedWidth) {
                    val kernel = horizontal[x]
                    var sum = unity / 2
                    var offset = y * width + kernel.start
                    for (weight in kernel.weights) {
                        sum += (source.get(offset++).toInt() and 255) * weight
                    }
                    intermediate[y * resizedWidth + x] = clip(sum).toByte()
                }
            }
        }
        val paddedWidth = (resizedWidth + 31) / 32 * 32
        val paddedHeight = (resizedHeight + 31) / 32 * 32
        val bytes = ByteBuffer.allocateDirect(paddedWidth * paddedHeight * Float.SIZE_BYTES)
            .order(java.nio.ByteOrder.nativeOrder())
        val output = bytes.asFloatBuffer()
        fun sample(index: Int): Int = (intermediate?.get(index) ?: source.get(index)).toInt() and 255
        for (y in 0 until resizedHeight) {
            val kernel = vertical[y]
            for (x in 0 until resizedWidth) {
                val value = if (height == resizedHeight) sample(y * resizedWidth + x) else {
                    var sum = unity / 2
                    var offset = kernel.start * resizedWidth + x
                    for (weight in kernel.weights) {
                        sum += sample(offset) * weight
                        offset += resizedWidth
                    }
                    clip(sum)
                }
                output.put(value / 255f)
            }
            repeat(paddedWidth - resizedWidth) { output.put(1f) }
        }
        repeat((paddedHeight - resizedHeight) * paddedWidth) { output.put(1f) }
        return bytes
    }

    private data class Kernel(val start: Int, val weights: IntArray)

    private fun coefficients(input: Int, output: Int): Array<Kernel> {
        val scale = input.toDouble() / output
        val filterScale = maxOf(1.0, scale)
        val radius = 3 * filterScale
        val inverse = 1 / filterScale
        return Array(output) { index ->
            val center = (index + 0.5) * scale
            val start = (center - radius + 0.5).toInt().coerceAtLeast(0)
            val end = (center + radius + 0.5).toInt().coerceAtMost(input)
            val values = DoubleArray(end - start) {
                val x = (it + start - center + 0.5) * inverse
                if (x >= -3 && x < 3) sinc(x) * sinc(x / 3) else 0.0
            }
            val total = values.sum()
            val weights = IntArray(values.size) {
                val normalized = if (total == 0.0) values[it] else values[it] / total
                (normalized * unity + if (normalized < 0) -0.5 else 0.5).toInt()
            }
            Kernel(start, weights)
        }
    }

    private fun sinc(x: Double): Double = if (x == 0.0) 1.0 else sin(x * PI) / (x * PI)
    private fun clip(value: Int): Int = (value shr precision).coerceIn(0, 255)
}
