package io.github.stefanlobbenmeier.copisteria

import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

internal object ClefRaster {
    fun eightBelow(image: BufferedImage, clef: Sym, staff: Staff): ClefVisualMark? {
        val space = staff.sp
        if (!space.isFinite() || space < 7) return null
        val x0 = maxOf(0, floor(clef.cx - 1.5 * space).toInt())
        val y0 = maxOf(0, floor(staff.y1 + 0.5 * space).toInt())
        val width = minOf(image.width, ceil(clef.cx + 1.5 * space).toInt()) - x0
        val height = minOf(image.height, ceil(staff.y1 + 4.2 * space).toInt()) - y0
        if (width <= 0 || height <= 0) return null
        val gray = grayPixels(image, x0, y0, width, height)
        val histogram = IntArray(256)
        gray.forEach { histogram[it.toInt() and 255]++ }
        if (histogram.indexOfLast { it > 0 } - histogram.indexOfFirst { it > 0 } < 60) return null
        val threshold = otsu(histogram, gray.size)
        fun candidates(level: Int): List<List<Int>> {
            val ink = BooleanArray(gray.size) { (gray[it].toInt() and 255) <= level }
            val holes = enclosedHoles(ink, width, height).filter { it.area >= maxOf(2.0, 0.025 * space * space) }
            return holes.groupBy { it.parent }.values.mapNotNull { contours ->
                if (contours.size != 2) return@mapNotNull null
                val (a, b) = contours.sortedBy { it.top }
                val left = minOf(a.left, b.left)
                val right = maxOf(a.right, b.right)
                val top = a.top
                val bottom = maxOf(a.bottom, b.bottom)
                if ((bottom - top).toDouble() !in (0.35 * space)..(1.5 * space) ||
                    (right - left).toDouble() !in (0.15 * space)..(1.05 * space) ||
                    top + y0 - staff.y1 !in (1.2 * space)..(3.0 * space) ||
                    abs((left + right) / 2.0 + x0 - clef.cx) > 0.65 * space ||
                    b.midY - a.midY !in (0.2 * space)..(0.9 * space) ||
                    abs(a.midX - b.midX) > 0.4 * space ||
                    a.boundsArea.toDouble() / b.boundsArea !in 0.25..4.0
                ) return@mapNotNull null
                // A letter B has a continuous vertical stem next to its two counters.
                val stem = (maxOf(0, left - ceil(0.35 * space).toInt()) until left).any { x ->
                    (top until bottom).count { y -> ink[y * width + x] } >= 0.9 * (bottom - top)
                }
                if (stem) null else listOf(left + x0, top + y0, right + x0, bottom + y0)
            }
        }
        val first = candidates(threshold).singleOrNull() ?: return null
        val second = candidates(minOf(230, threshold + 32)).singleOrNull() ?: return null
        return first.takeIf { it.zip(second).all { (a, b) -> abs(a - b) <= 0.25 * space } }?.let(::ClefVisualMark)
    }

    private fun otsu(histogram: IntArray, count: Int): Int {
        val sum = histogram.indices.sumOf { it.toDouble() * histogram[it] }
        var best = -1.0
        var threshold = 0
        var weight = 0
        var moment = 0.0
        for (i in histogram.indices) {
            weight += histogram[i]
            moment += i.toDouble() * histogram[i]
            if (weight == 0 || weight == count) continue
            val difference = moment / weight - (sum - moment) / (count - weight)
            val variance = weight.toDouble() * (count - weight) * difference * difference
            if (variance > best) {
                best = variance
                threshold = i
            }
        }
        return threshold
    }

    private data class Hole(
        val parent: Int, val left: Int, val top: Int, val right: Int, val bottom: Int, val area: Double,
    ) {
        val midX get() = (left + right) / 2.0
        val midY get() = (top + bottom) / 2.0
        val boundsArea get() = (right - left) * (bottom - top)
    }

    private val dx = intArrayOf(1, 1, 0, -1, -1, -1, 0, 1)
    private val dy = intArrayOf(0, 1, 1, 1, 0, -1, -1, -1)

    /** Eight-connected ink and four-connected paper give one surrounding ink contour per enclosed counter. */
    private fun enclosedHoles(ink: BooleanArray, width: Int, height: Int): List<Hole> {
        val regions = IntArray(ink.size) { -1 }
        val queue = IntArray(ink.size)
        fun neighbor(pixel: Int, direction: Int): Int {
            val x = pixel % width + dx[direction]
            val y = pixel / width + dy[direction]
            return if (x in 0 until width && y in 0 until height) y * width + x else -1
        }
        for (start in ink.indices) {
            if (regions[start] >= 0) continue
            val foreground = ink[start]
            queue[0] = start
            regions[start] = start
            var head = 0
            var tail = 1
            while (head < tail) {
                val at = queue[head++]
                for (d in 0..7 step if (foreground) 1 else 2) {
                    val next = neighbor(at, d)
                    if (next >= 0 && regions[next] < 0 && ink[next] == foreground) {
                        regions[next] = start
                        queue[tail++] = next
                    }
                }
            }
        }

        val outside = ink.indices.filter { !ink[it] &&
            (it % width == 0 || it % width == width - 1 || it / width == 0 || it / width == height - 1) }
            .map { regions[it] }.toSet()
        return ink.indices.mapNotNull { water ->
            if (ink[water] || regions[water] != water || water in outside) return@mapNotNull null
            val start = water - 1
            if (start < 0 || !ink[start]) return@mapNotNull null
            // Follow the ink border around the paper hole, using the paper pixel on
            // the right to pick the first edge, then the prior contour pixel.
            fun adjacent(at: Int, incoming: Int, turn: Int): Pair<Int, Int>? {
                for (step in 1..8) {
                    val direction = (incoming + turn * step).mod(8)
                    val next = neighbor(at, direction)
                    if (next >= 0 && ink[next]) return next to direction
                }
                return null
            }
            val (initial, firstDirection) = adjacent(start, 0, 1) ?: return@mapNotNull null
            var current = start
            var incoming = firstDirection
            var minX = start % width
            var maxX = minX
            var minY = start / width
            var maxY = minY
            var twiceArea = 0.0
            repeat(ink.size * 8) {
                val (next, direction) = adjacent(current, incoming, -1) ?: return@mapNotNull null
                val x = current % width
                val y = current / width
                val nx = next % width
                val ny = next / width
                twiceArea += x.toDouble() * ny - nx.toDouble() * y
                minX = minOf(minX, nx)
                maxX = maxOf(maxX, nx)
                minY = minOf(minY, ny)
                maxY = maxOf(maxY, ny)
                if (next == start && current == initial) {
                    return@mapNotNull Hole(regions[start], minX, minY, maxX + 1, maxY + 1, abs(twiceArea) / 2)
                }
                current = next
                incoming = (direction + 4) % 8
            }
            null
        }
    }
}
