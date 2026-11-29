package com.barelyhuman.mobileollama.agent

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextToolCallsTest {
    private val known = setOf("read_file", "edit_file")

    @Test fun `tagged call`() {
        val (rest, calls) = TextToolCalls.extract(
            """Let me look. <tool_call>{"name":"read_file","arguments":{"path":"a.txt"}}</tool_call>""", known,
        )!!
        assertEquals("Let me look.", rest)
        assertEquals("read_file", calls.single().function.name)
        assertEquals("a.txt", calls.single().function.arguments.jsonObject["path"]!!.jsonPrimitive.content)
    }

    @Test fun `fenced call using parameters key`() {
        val (_, calls) = TextToolCalls.extract("```json\n{\"name\": \"read_file\", \"parameters\": {\"path\": \"b\"}}\n```", known)!!
        assertEquals("b", calls.single().function.arguments.jsonObject["path"]!!.jsonPrimitive.content)
    }

    @Test fun `bare object and openai style function wrapper`() {
        assertEquals("read_file", TextToolCalls.extract("""{"name":"read_file","arguments":{"path":"x"}}""", known)!!.second.single().function.name)
        assertEquals("edit_file", TextToolCalls.extract("""{"function":{"name":"edit_file","arguments":"{}"}}""", known)!!.second.single().function.name)
    }

    @Test fun `multiple tagged calls`() {
        val text = """<tool_call>{"name":"read_file","arguments":{"path":"a"}}</tool_call><tool_call>{"name":"read_file","arguments":{"path":"b"}}</tool_call>"""
        assertEquals(2, TextToolCalls.extract(text, known)!!.second.size)
    }

    @Test fun `unknown tools and ordinary json answers are left alone`() {
        assertNull(TextToolCalls.extract("""<tool_call>{"name":"rm_rf","arguments":{}}</tool_call>""", known))
        assertNull(TextToolCalls.extract("""{"result": 42, "name": "Bob"}""", known))
        assertNull(TextToolCalls.extract("Here is some prose with {braces}.", known))
    }
}
