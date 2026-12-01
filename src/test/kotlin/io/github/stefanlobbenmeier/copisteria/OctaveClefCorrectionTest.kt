package io.github.stefanlobbenmeier.copisteria

import java.awt.Color
import java.awt.image.BufferedImage
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class OctaveClefCorrectionTest {
    private val staff = Staff(emptyList(), 20.0, 20.0, 100.0, 0.0, 300.0, 0, 0, null)
    private val clef = Sym(0, "clef_G2", emptyMap(), 1.0, 0, listOf(140.0, 20.0, 160.0, 135.0),
        JsonObject(emptyMap()), JsonObject(emptyMap()), JsonObject(emptyMap()), 0, 0, false, 0, false)
    private val token = TokenReading(Presence(1.0, 1.0, 1.0), Head("clef_G2", 1.0))
    private val reading = Reading(Layout(listOf(clef), listOf(staff), emptyList(), 20.0, 300.0, 300.0, false),
        mapOf(0 to token), emptyMap())

    @Test
    fun attachedRasterDigitChangesOnlyTheWriterReading() {
        val image = glyph(holes = 2)
        assertNotNull(ClefRaster.eightBelow(image, clef, staff))
        val correction = OctaveClefCorrection(reading, image)
        assertEquals("clef_G2", reading.tok.getValue(0).cls.v)
        assertEquals(Head("clef_G2_8b", 0.0), correction.reading.tok.getValue(0).cls)
        assertEquals("G2_8b", correction.resolve(0, 0, listOf(clef), 180.0, "G2", "G2"))
        assertEquals("G2_8b", correction.resolve(0, 1, emptyList(), 180.0, "G2_8b", "G2"))
        assertEquals(listOf("eight-below-clef-in-raster", "explicit-clef-over-measure-head", "carry-until-explicit-clef-change"),
            correction.decisions.map { it.reason })
    }

    @Test
    fun singleCounterAndOffCenterDigitStayUnchanged() {
        assertNull(ClefRaster.eightBelow(glyph(holes = 1), clef, staff))
        assertNull(ClefRaster.eightBelow(glyph(holes = 2, x = 200), clef, staff))
    }

    @Test
    fun aMidbarClefDoesNotChangeEarlierPitches() {
        val correction = OctaveClefCorrection(reading, glyph(holes = 1))
        assertEquals("G2", correction.resolve(0, 0, listOf(clef), 130.0, "G2", "G2_8b"))
        assertEquals("midbar-clef-starts-after-first-note", correction.decisions.single().reason)
    }

    private fun glyph(holes: Int, x: Int = 150): BufferedImage {
        val image = BufferedImage(300, 300, BufferedImage.TYPE_BYTE_GRAY)
        val graphics = image.createGraphics()
        try {
            graphics.color = Color.WHITE
            graphics.fillRect(0, 0, 300, 300)
            graphics.color = Color.BLACK
            graphics.fillRect(x, 30, 2, 108)
            graphics.fillOval(x - 9, 135, 19, 15)
            graphics.fillOval(x - 9, 146, 19, 17)
            graphics.color = Color.WHITE
            graphics.fillOval(x - 6, 138, 13, 9)
            if (holes == 2) graphics.fillOval(x - 6, 149, 13, 11)
        } finally {
            graphics.dispose()
        }
        return image
    }
}
