package com.barelyhuman.kamal.assistant

import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptSizeTest {
    @Test fun `persona stays short`() {
        assertTrue("persona is ${PERSONA.length} chars", PERSONA.length <= 450)
        assertEquals(PERSONA, DefaultPrompt.build())
    }

    @Test fun `specs have no blank descriptions`() {
        val tools = memoryTools(InMemoryMemory()) + webTools(object : WebClient {
            override suspend fun search(query: String, maxResults: Int) = emptyList<SearchHit>()
            override suspend fun fetch(url: String) = FetchedPage(url, "")
        })
        for (t in tools) {
            val fn = t.spec()["function"]!!.jsonObject
            assertTrue(fn["description"].toString().length > 3)
            for ((name, p) in fn["parameters"]!!.jsonObject["properties"]!!.jsonObject) {
                val d = p.jsonObject["description"]
                assertTrue("${t.name}.$name has a blank description", d == null || d.toString().trim('"').isNotBlank())
            }
        }
    }

    @Test fun `tracking params are stripped and menu lines dropped`() {
        assertEquals("https://a.com/p?id=3", cleanUrl("https://a.com/p?utm_source=x&id=3&fbclid=z&ref=q"))
        assertEquals("https://a.com/p", cleanUrl("https://a.com/p?gclid=1"))
        val text = HttpWebClient.htmlToText("<div>Home</div><div>About us</div><p>This is a real sentence with enough text.</p><div>Done.</div>")
        assertEquals("This is a real sentence with enough text.\nDone.", text)
    }
}
