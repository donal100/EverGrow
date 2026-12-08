package com.niki914.zafiro.chat

import com.niki914.okia.message.Message
import com.niki914.okia.message.ToolCallOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ToolResultPreviewTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `large result produces stable preview and preserves exact original`() {
        val body = "{\"status\":\"running\",\"session\":\"abc\",\"output\":\"" + "x".repeat(10_000) + "\"}"
        val input = listOf(Message.ToolResult("call-a", "shell", ToolCallOutcome.Success(body)))
        val projected = ToolResultPreview.project(input, tmp.root)
        val output = projected.single() as Message.ToolResult
        assertEquals("call-a", output.callId)
        assertEquals(input.single().outcome, ToolCallOutcome.Success(body))
        val content = (output.outcome as ToolCallOutcome.Success).content
        assertTrue(content.length < body.length)
        val envelope = Json.parseToJsonElement(content).jsonObject
        assertEquals(body, File(envelope.getValue("recorded_output_path").jsonPrimitive.content).readText())
        assertEquals("abc", envelope.getValue("shell").jsonObject.getValue("session").jsonPrimitive.content)
        assertEquals(projected, ToolResultPreview.project(input, tmp.root))
        assertEquals(1, tmp.root.listFiles()?.size)
    }

    @Test fun `small and unrelated results are not rewritten`() {
        val input = listOf(
            Message.ToolResult("a", "execute_python", ToolCallOutcome.Success("OK")),
            Message.ToolResult("b", "load_skill", ToolCallOutcome.Success("x".repeat(9000))),
        )
        assertSame(input, ToolResultPreview.project(input, tmp.root))
    }

    @Test fun `failure keeps the error and storage failure keeps the original result`() {
        val input = listOf(Message.ToolResult("a", "execute_python", ToolCallOutcome.Failure("exit failure", "x".repeat(9000))))
        val projected = ToolResultPreview.project(input, tmp.root).single() as Message.ToolResult
        val failure = projected.outcome as ToolCallOutcome.Failure
        assertEquals("exit failure", failure.message)
        assertTrue(failure.content.orEmpty().contains("exit failure"))
        assertSame(input, ToolResultPreview.project(input, tmp.newFile()))
    }
}
