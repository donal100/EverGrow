package com.niki914.zafiro.app.backup

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Portable encrypted backup of explicit Evergrow credential slots, not app data or executable code. */
internal object CredentialBackup {
    private val magic = "EVGR2".toByteArray(Charsets.US_ASCII)
    private const val limit = 2 * 1024 * 1024
    private val slots = setOf(
        "settings/llm/saved_configs.json", "settings/proxy.json", "settings/chess_llm.json",
        "settings/tools/mcp/service.json", "settings/tools/mcp/servers.json",
        "qwen_asr_key.txt", "google_maps_key.txt",
        "tool_output/firestore/.token", "tool_output/qwen/asr.token",
        "tool_output/qwen/payg.token", "tool_output/qwen/token_plan.token",
        "tool_output/evergrow/.token", "tool_output/openrouter/.token", "tool_output/serpapi/.token",
        "tool_output/deepseek/.token", "tool_output/together/.token", "tool_output/minimax/.token",
        "tool_output/kimi/.token", "tool_output/terse/.token", "tool_output/openai/.token",
    )

    private fun InputStream.readBounded(max: Int = limit): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            val n = read(chunk)
            if (n < 0) return out.toByteArray()
            require(out.size() + n <= max)
            out.write(chunk, 0, n)
        }
    }

    private fun cipher(mode: Int, pass: CharArray, salt: ByteArray, nonce: ByteArray): Cipher {
        val spec = PBEKeySpec(pass, salt, 600_000, 256)
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally { spec.clearPassword() }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD(magic)
            }
        } finally { key.fill(0) }
    }

    fun seal(plain: ByteArray, pass: CharArray): ByteArray {
        require(plain.size <= limit - 49)
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        return magic + salt + nonce + cipher(Cipher.ENCRYPT_MODE, pass, salt, nonce).doFinal(plain)
    }

    fun open(blob: ByteArray, pass: CharArray): ByteArray {
        require(blob.size in 49..limit && blob.copyOfRange(0, 5).contentEquals(magic))
        return cipher(Cipher.DECRYPT_MODE, pass, blob.copyOfRange(5, 21), blob.copyOfRange(21, 33))
            .doFinal(blob, 33, blob.size - 33)
    }

    fun export(context: Context, uri: Uri, pass: CharArray): Int {
        val values = JSONObject()
        for (slot in slots) {
            val file = File(context.filesDir, slot)
            if (file.isFile) values.put(slot, AtomicFile(file).openRead().use { it.readBounded().toString(Charsets.UTF_8) })
        }
        require(values.length() > 0)
        val payload = values.toString().toByteArray(Charsets.UTF_8)
        val encrypted = try { seal(payload, pass) } finally { payload.fill(0) }
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(encrypted) }
        return values.length()
    }

    /** Validate every slot before writing; leave existing credential files in place. */
    fun restore(context: Context, uri: Uri, pass: CharArray): Int {
        val encrypted = checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBounded() }
        val plain = open(encrypted, pass)
        val values = try { JSONObject(plain.toString(Charsets.UTF_8)) } finally { plain.fill(0) }
        val files = values.keys().asSequence().map { slot ->
            require(slot in slots)
            val value = values.get(slot) as? String ?: error("Invalid credential entry")
            if (slot.endsWith(".json")) {
                val json = JSONObject(value)
                if (slot == "settings/llm/saved_configs.json") json.getJSONArray("configs")
            }
            File(context.filesDir, slot) to value
        }.toList()
        require(files.isNotEmpty())
        var written = 0
        for ((file, value) in files) {
            // Android restore or a preinstalled configuration may already have this slot.
            // A seed model file without a key does not count as restored credentials.
            val hasCredentials = if (file.name == "saved_configs.json") {
                file.isFile && !isSeedModelFile(file)
            } else file.exists()
            if (hasCredentials) continue
            val parent = checkNotNull(file.parentFile)
            check(parent.isDirectory || parent.mkdirs())
            val atomic = AtomicFile(file)
            val stream = atomic.startWrite()
            try {
                stream.write(value.toByteArray(Charsets.UTF_8))
                atomic.finishWrite(stream)
            } catch (e: Exception) {
                atomic.failWrite(stream)
                throw e
            }
            written++
        }
        return written
    }

    private fun isSeedModelFile(file: File): Boolean = runCatching {
        val configs = JSONObject(AtomicFile(file).openRead().use { it.readBounded().toString(Charsets.UTF_8) })
            .getJSONArray("configs")
        (0 until configs.length()).none { configs.getJSONObject(it).optString("api_key").isNotBlank() }
    }.getOrDefault(false)
}
