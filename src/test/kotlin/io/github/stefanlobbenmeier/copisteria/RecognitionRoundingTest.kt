package io.github.stefanlobbenmeier.copisteria

import kotlin.test.Test
import kotlin.test.assertEquals

class RecognitionRoundingTest {
    @Test
    fun roundsExactHalfwayValuesToEvenLikePython() {
        assertEquals(1.2, RecognitionPipeline.round(1.25, 1))
        assertEquals(1.8, RecognitionPipeline.round(1.75, 1))
        assertEquals(-1.2, RecognitionPipeline.round(-1.25, 1))
        assertEquals(0.0312, RecognitionPipeline.round(0.03125f, 4))
        assertEquals((-0.0).toRawBits(), RecognitionPipeline.round(-0.0001, 3).toRawBits())
    }

    @Test
    fun roundsTheBinaryValueWithoutSnappingCoordinatesNearTheCutoff() {
        assertEquals(2.67, RecognitionPipeline.round(2.675, 2))
        assertEquals(1320.3, RecognitionPipeline.round(1320.3499081929524, 1))
        assertEquals(1320.4, RecognitionPipeline.round(1320.35003206465, 1))
    }
}
