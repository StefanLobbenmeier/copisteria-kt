package io.github.stefanlobbenmeier.copisteria

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TokenReadingTest {
    @Test
    fun acceptsUpstreamUnprintedMeterKeyAndClef() {
        val token = Json.decodeFromString<TokenReading>(
            """
            {
              "cls": {"v": "measure", "p": 1.0},
              "real": {"det": 1.0, "p": 1.0, "ev": 0.0},
              "time": {"v": null, "p": 1.0},
              "key": {"v": null, "p": 1.0},
              "clef": {"v": null, "p": 1.0},
              "time_p": [0.1, 0.9]
            }
            """.trimIndent()
        )
        assertNull(assertNotNull(token.time).v)
        assertNull(assertNotNull(token.key).v)
        assertNull(assertNotNull(token.clef).v)
        assertEquals(listOf(0.1, 0.9), token.timeP)
    }
}
