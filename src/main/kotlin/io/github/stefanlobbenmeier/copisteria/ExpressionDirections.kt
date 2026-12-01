package io.github.stefanlobbenmeier.copisteria

import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import kotlin.math.abs

// Positioned expression directions and dash detection ported from KobiMusic Copisteria, write.py. See NOTICE.
internal object ExpressionDirections {
    private val roles = setOf("dir", "tempo", "expression", "words")

    fun attach(
        layout: Layout, notes: Map<Int, List<ScoreEvents.Event>>, texts: List<TextBox>, image: BufferedImage?,
    ) {
        val mask by lazy {
            val raster = checkNotNull(image)
            val gray = grayPixels(raster, 0, 0, raster.width, raster.height)
            InkPixels.dark(PageInk(raster.width, raster.height, gray).levels, false)
        }
        for (text in texts) {
            if (text.role !in roles || text.xyxy.size != 4 || !text.xyxy.all(Double::isFinite)) continue
            val word = text.text.trim()
            val letterCount = word.codePoints().filter(Character::isLetter).count()
            val length = word.codePoints().filter { it != ' '.code }.count()
            if (letterCount < maxOf(2.0, 0.6 * length)) continue
            val (left, top, right, bottom) = text.xyxy
            val x = (left + right) / 2
            val y = (top + bottom) / 2
            var nearestStaff: Int? = null
            var distance = Double.POSITIVE_INFINITY
            for ((staffIndex, events) in notes) {
                val staff = layout.staves[staffIndex]
                val spaces = maxOf(0.0, staff.y0 - y, y - staff.y1) / staff.sp
                if (events.isNotEmpty() && spaces <= 6 && spaces < distance &&
                    x in (staff.x0 - 2 * staff.sp)..(staff.x1 + 2 * staff.sp)
                ) {
                    nearestStaff = staffIndex
                    distance = spaces
                }
            }
            val staffIndex = nearestStaff ?: continue
            val staff = layout.staves[staffIndex]
            val events = notes.getValue(staffIndex)
            val nearest = events.minBy { abs(it.symbol.cx - left) }
            val below = y > staff.mid
            val dashEnd = image?.let { dashesAfter(mask, it.width, it.height, text.xyxy, staff.sp) }
            if (dashEnd == null) {
                nearest.before += ScoreEvents.Direction(left, "words", word, below)
            } else {
                nearest.before += ScoreEvents.Direction(left, "words_dashes", word, below)
                val last = events.asSequence().takeWhile { it.symbol.cx <= dashEnd }.maxByOrNull { it.symbol.cx }
                (last ?: nearest).after += ScoreEvents.Direction(dashEnd.toDouble(), "dashes_stop", below = below)
            }
        }
    }

    private fun dashesAfter(ink: ByteBuffer, width: Int, height: Int, box: Box, space: Double): Int? {
        val (_, y0, x1, y1) = box
        val textHeight = maxOf(1.0, y1 - y0)
        val top = maxOf(0, (y0 + 0.2 * textHeight).toInt())
        val bottom = minOf(height, (y1 - 0.1 * textHeight).toInt())
        val start = maxOf(0, x1.toInt())
        val limit = minOf(width, (x1 + 80 * space).toInt())
        if (bottom - top < 2 || limit - start < 4) return null

        fun marked(x: Int, y: Int) = ink.get(y * width + x) != 0.toByte()
        fun columnHasInk(x: Int) = (top until bottom).any { marked(x, it) }
        var x = start
        var last = start
        var count = 0
        while (x < limit) {
            if (!columnHasInk(x)) {
                x++
                continue
            }
            val first = x++
            while (x < limit && columnHasInk(x)) x++
            val strokeWidth = x - first
            if (strokeWidth < 0.25 * space) continue
            if (first - last > 3 * space || strokeWidth > 2 * space) break
            val rows = (top until bottom).count { y -> (first until x).any { marked(it, y) } }
            if (rows > maxOf(2.0, 0.4 * space)) break
            count++
            last = x
        }
        return last.takeIf { count >= 2 }
    }
}
