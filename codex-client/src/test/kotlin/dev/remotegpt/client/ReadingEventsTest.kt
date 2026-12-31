package dev.remotegpt.client

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import kotlin.test.*

class ReadingEventsTest {
    @Test fun `generated images keep their saved path and failures take priority over prompts`() {
        val image = Timeline.parseItem(buildJsonObject {
            put("id", "i"); put("type", "imageGeneration"); put("savedPath", "/result.png"); put("failure", JsonNull)
        }, "t", true)
        assertEquals(listOf("/result.png"), image.imagePaths)
        assertFalse(image.failed)
        val failed = Timeline.parseItem(buildJsonObject {
            put("id", "j"); put("type", "imageGeneration"); put("revisedPrompt", "prompt")
            putJsonObject("failure") { put("message", "Unavailable") }
        }, "t", true)
        assertTrue(failed.failed)
        assertTrue("Unavailable" in failed.text)
    }

    @Test fun `MCP failures and structured results are preserved in the disclosure`() {
        val call = Timeline.parseItem(buildJsonObject {
            put("id", "m"); put("type", "mcpToolCall"); put("tool", "inspect")
            putJsonObject("error") { put("message", "Unavailable") }
        }, "t", true)
        assertTrue(call.failed)
        assertTrue("Unavailable" in call.text && "inspect" in call.text)
        val result = Timeline.parseItem(buildJsonObject {
            put("id", "s"); put("type", "webSearch"); put("query", "example")
        }, "t", true)
        assertEquals("example", wireJson.parseToJsonElement(result.text).jsonObject.string("query"))
    }
}
