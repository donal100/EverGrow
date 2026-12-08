package com.niki914.zafiro.chat

import com.niki914.okia.message.Message
import com.niki914.okia.message.ToolCallOutcome
import com.niki914.zafiro.chat.agentic.buildin.TextToolResultCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest

/** Stable, request-only previews for large Python and shell results. */
internal object ToolResultPreview {
    private const val INLINE_CHARS = 4096
    private const val EDGE_CHARS = 768
    private val shellFields = setOf("ok", "status", "exit_code", "exitCode", "session", "session_id", "alias", "timed_out", "error_code")

    fun project(history: List<Message>, directory: File): List<Message> {
        var changed = false
        val projected = history.map { message ->
            val next = if (message is Message.ToolResult) projectResult(message, directory) else message
            if (next !== message) changed = true
            next
        }
        return if (changed) projected else history
    }

    private fun projectResult(result: Message.ToolResult, directory: File): Message.ToolResult {
        if (result.toolName != "shell" && result.toolName != "execute_python") return result
        val outcome = result.outcome
        val raw = when (outcome) {
            is ToolCallOutcome.Success -> outcome.content
            is ToolCallOutcome.Failure -> outcome.content
            else -> null
        } ?: return result
        if (raw.length <= INLINE_CHARS) return result
        val bytes = raw.toByteArray(Charsets.UTF_8)
        val artifact = archive(directory, bytes) ?: return result
        val text = if (result.toolName == "execute_python") TextToolResultCodec.decode(raw) else null
        val shell = if (result.toolName == "shell") {
            runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        } else null
        val body = text?.payload ?: (shell?.get("output") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: raw
        val preview = buildJsonObject {
            put("tool", result.toolName)
            put("ok", outcome is ToolCallOutcome.Success)
            if (outcome is ToolCallOutcome.Failure) put("error", outcome.message)
            text?.code?.let { put("code", it) }
            put("preview", if (body.length <= 2 * EDGE_CHARS) body else {
                val headEnd = EDGE_CHARS - if (body[EDGE_CHARS - 1].isHighSurrogate()) 1 else 0
                val tailStart = body.length - EDGE_CHARS
                body.substring(0, headEnd) + "\n[… omitted …]\n" +
                    body.substring(tailStart + if (body[tailStart].isLowSurrogate()) 1 else 0)
            })
            put("recorded_output_bytes", bytes.size)
            put("recorded_output_path", artifact.absolutePath)
            put("read_hint", "Use execute_python or shell to read only the needed range from the recorded output file.")
            if (shell != null) {
                put("shell", buildJsonObject {
                    for (key in shellFields) {
                        val value = shell[key] as? JsonPrimitive ?: continue
                        if (value.content.length <= 256) put(key, value)
                    }
                })
            }
        }.toString()
        return when (outcome) {
            is ToolCallOutcome.Success -> result.copy(outcome = outcome.copy(content = preview))
            is ToolCallOutcome.Failure -> result.copy(outcome = outcome.copy(content = preview))
            else -> result
        }
    }

    private fun archive(directory: File, bytes: ByteArray): File? = runCatching {
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
        val id = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        val target = directory.resolve("$id.log")
        if (!target.isFile) {
            val temp = File.createTempFile("preview-", ".tmp", directory)
            try {
                temp.writeBytes(bytes)
                check(temp.renameTo(target) || target.isFile)
            } finally {
                temp.delete()
            }
        }
        target.takeIf { it.length() == bytes.size.toLong() }
    }.getOrNull()
}
