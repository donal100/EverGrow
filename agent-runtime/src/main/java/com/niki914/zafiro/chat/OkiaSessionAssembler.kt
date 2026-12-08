package com.niki914.zafiro.chat

import com.niki914.logging.Logger
import com.niki914.okia.ImageSaver
import com.niki914.okia.Okia
import com.niki914.okia.TurnOptions
import com.niki914.okia.conversation.Conversation
import com.niki914.okia.conversation.SessionSnapshot
import com.niki914.okia.error.LLMError
import com.niki914.okia.error.RetryPolicy
import com.niki914.okia.event.TurnEvent
import com.niki914.okia.hooks.Hooks
import com.niki914.okia.hooks.SerializationHolder
import com.niki914.okia.loop.RequestLogger
import com.niki914.okia.message.ContentBlock
import com.niki914.okia.message.Message
import com.niki914.okia.message.ToolCallOutcome
import com.niki914.okia.protocol.AnthropicMessagesProtocol
import com.niki914.okia.protocol.ChatProtocol
import com.niki914.okia.protocol.GoogleOpenAiCompat
import com.niki914.okia.protocol.OpenAIChatCompletionCompat
import com.niki914.okia.protocol.OpenAIChatCompletionProtocol
import com.niki914.okia.protocol.OpenAIResponsesProtocol
import com.niki914.okia.tooling.ToolRegistry
import com.niki914.zafiro.chat.agentic.AndroidImageLoader
import com.niki914.zafiro.chat.agentic.python.PyRuntime
import com.niki914.zafiro.chat.agentic.shell.SessionRegistry
import com.niki914.zafiro.chat.agentic.shell.TerminalSessionPool
import com.niki914.zafiro.chat.compaction.ContextPruner
import com.niki914.zafiro.settings.model.LlmProtocol
import com.niki914.zafiro.util.ToolOutputTruncator
import com.niki914.zafiro.settings.model.RuntimeLlmConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** 孤儿工具调用兜底文案：只说结果缺失与疑似异常中断，不断言进程被杀。 */
private const val TOOL_RESULT_MISSING =
    "Tool result missing: execution may have been interrupted abnormally."

internal class LlmConfigRequiredException : IllegalStateException("LLM config is required")

/**
 * Okia 实例装配器与生命周期持有者。
 *
 * 负责协议解析、OkiaConfig 组装、Hooks 挂载以及会话流转发。
 */
internal class OkiaSessionAssembler(
    private val toolRegistry: ToolRegistry,
    private val imageLoader: AndroidImageLoader?,
    private val ensureImageSaver: suspend () -> ImageSaver?,
) {
    internal companion object {
        const val LOG_TAG = "niki914_zafiro_OkiaSessionAssembler"

        /** 摘要失败日志里保留的响应体字符数：够看清 4xx 原因，又不至于刷屏。 */
        private const val SUMMARY_ERROR_BODY_CHARS = 600

        /**
         * 请求级诊断：每段 HTTP 请求一行。出问题时用来区分「一个请求在复读」
         * 与「app 在反复重发」——okia 无 Logger，由宿主注入实现。
         */
        val androidRequestLogger = object : RequestLogger {
            override fun started(segment: Int, attempt: Int) {
                Logger.i(LOG_TAG, "request start segment=$segment attempt=$attempt")
            }

            override fun completed(
                segment: Int,
                attempt: Int,
                elapsedMs: Long,
                stopReason: String?,
                failed: Boolean,
            ) {
                Logger.i(
                    LOG_TAG,
                    "request done segment=$segment attempt=$attempt elapsedMs=$elapsedMs " +
                            "stopReason=${stopReason ?: "null"} failed=$failed"
                )
            }
        }

        internal val compactPruningHook = object : Hooks {
            override suspend fun beforeSerialization(request: SerializationHolder) {
                val outcome = ContextPruner.prune(request.history)
                if (outcome.hasCompacted) {
                    request.write(request.snapshot, outcome.messages, "compact_prune")
                    Logger.i(
                        LOG_TAG,
                        "compactPruningHook pruned: ${request.history.size} -> ${outcome.messages.size} (dropped ${outcome.prunedCount})"
                    )
                }
            }
        }
    }

    private val toolPreviewHook = object : Hooks {
        override suspend fun beforeSerialization(request: SerializationHolder) {
            // Projection only: the stored history and UI keep the original outcome.
            val projected = withContext(Dispatchers.IO) {
                val dir = ToolOutputTruncator.defaultExportDir() ?: return@withContext null
                ToolResultPreview.project(request.history, dir.resolve("previews"))
            }
            if (projected != null && projected !== request.history) {
                request.write(request.snapshot, projected, "tool_result_preview")
            }
        }
    }

    var activeSession: Okia? = null
    var sessionProtocol: LlmProtocol? = null
        private set

    private val conversationForwardScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val conversationFlow = MutableStateFlow<Conversation?>(null)
    private var sessionForwardJob: Job? = null

    val currentConversation: StateFlow<Conversation?> get() = conversationFlow

    var okiaFactory: AgentSessionEngine.OkiaFactory =
        AgentSessionEngine.OkiaFactory { protocol, restore, config ->
            openOkiaWithDefaultProtocol(protocol, restore, config)
        }

    fun resetForTest() {
        kotlinx.coroutines.runBlocking { activeSession?.close() }
        activeSession = null
        sessionProtocol = null
        sessionForwardJob?.cancel()
        sessionForwardJob = null
        conversationFlow.value = null
        okiaFactory = AgentSessionEngine.OkiaFactory { protocol, restore, config ->
            openOkiaWithDefaultProtocol(protocol, restore, config)
        }
    }

    suspend fun obtainSession(
        protocol: LlmProtocol?,
        config: ResolvedLlmConfig,
        restore: SessionSnapshot? = null,
        forceNew: Boolean = false,
    ): Okia {
        if (!forceNew && restore == null) {
            activeSession?.takeIf { sessionProtocol == protocol }?.let { return it }
        }
        val carried = restore ?: activeSession?.takeIf { sessionProtocol != protocol }?.export()
        activeSession?.close()
        return openSession(protocol ?: LlmProtocol.Default, config, carried).also {
            activeSession = it
            sessionProtocol = protocol
            forwardConversation(it)
        }
    }

    private suspend fun openSession(
        protocol: LlmProtocol,
        config: ResolvedLlmConfig,
        restore: SessionSnapshot?,
    ): Okia = okiaFactory.create(protocol, restore, config)

    private fun forwardConversation(session: Okia) {
        sessionForwardJob?.cancel()
        sessionForwardJob = conversationForwardScope.launch {
            session.conversation.collect { conversationFlow.value = it }
        }
    }

    suspend fun closeSession() {
        activeSession?.close()
        activeSession = null
        sessionProtocol = null
        sessionForwardJob?.cancel()
        sessionForwardJob = null
        conversationFlow.value = null
    }

    suspend fun resetConversation() {
        PyRuntime.kill()
        TerminalSessionPool.closeAll()
        SessionRegistry.clear()
        closeSession()
    }

    suspend fun stopCurrentRound() {
        activeSession?.stop()
    }

    private suspend fun openOkiaWithDefaultProtocol(
        protocol: LlmProtocol,
        restore: SessionSnapshot?,
        config: ResolvedLlmConfig,
    ): Okia {
        val endpoint = config.endpoint.ifBlank { protocolDefaultEndpointFallback(protocol) }
        val wireProtocol = wireProtocolFor(protocol)
        val saver = ensureImageSaver()
        return Okia.open(wireProtocol, restore) {
            this.endpoint = endpoint
            apiKey = config.apiKey
            model = config.model
            hooks += killToolResourcesHook
            hooks += fixIncompleteToolCallsHook
            hooks += compactPruningHook
            hooks += toolPreviewHook
            idleTimeoutSeconds = config.idleTimeoutSeconds ?: AgentSessionEngine.NO_IDLE_TIMEOUT_SECONDS
            retryPolicy = RetryPolicy(maxAttempts = config.retryMaxAttempts)
            maxTokens = config.maxTokens
            toolRegistry = this@OkiaSessionAssembler.toolRegistry
            imageLoader = this@OkiaSessionAssembler.imageLoader
            imageSaver = saver
            supportsImages = imageLoader != null && config.supportsImages
            thinkingLevel = config.thinkingLevel
            proxy = config.proxy
            requestLogger = androidRequestLogger
            repetitionConfig = config.repetitionSensitivity.toRepetitionConfig()
        }
    }

    internal fun isImageSupported(configSupportsImages: Boolean): Boolean {
        return imageLoader != null && configSupportsImages
    }

    internal fun protocolDefaultEndpointFallback(protocol: LlmProtocol): String {
        return when (protocol) {
            LlmProtocol.DeepSeek -> "https://api.deepseek.com/chat/completions"
            LlmProtocol.OpenAiChatCompletions -> "https://api.openai.com/v1/chat/completions"
            LlmProtocol.GoogleOpenAi ->
                "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"

            LlmProtocol.OpenAiResponses -> "https://api.openai.com/v1/responses"
            LlmProtocol.AnthropicMessages -> "https://api.anthropic.com/v1/messages"
        }
    }

    private fun wireProtocolFor(protocol: LlmProtocol): ChatProtocol = when (protocol) {
        LlmProtocol.DeepSeek -> OpenAIChatCompletionProtocol()
        LlmProtocol.OpenAiChatCompletions ->
            OpenAIChatCompletionProtocol(Json, OpenAIChatCompletionCompat())

        LlmProtocol.GoogleOpenAi ->
            OpenAIChatCompletionProtocol(Json, GoogleOpenAiCompat())

        LlmProtocol.OpenAiResponses -> OpenAIResponsesProtocol()
        LlmProtocol.AnthropicMessages -> AnthropicMessagesProtocol()
    }

    /**
     * 用「重放前缀」的方式生成摘要（对齐 DeepSeek Harness）：
     * 开一个配置相同的会话，把真实的消息序列原样 append 回去，
     * 最后把压缩指令作为一条 user 消息发送。前缀一致 -> KV cache 命中。
     *
     * 重放被服务端拒绝（4xx / 空回合 / 超时）时退回「只发指令」重试一次：
     * 摘要功能不能因此停摆，且失败原因（code / status / body 片段）写日志。
     */
    suspend fun generateSummary(
        protocol: LlmProtocol,
        config: ResolvedLlmConfig,
        systemPrompt: String,
        messages: List<Message>,
        instruction: String,
    ): String {
        Logger.i(
            LOG_TAG,
            "summary request: replay=${messages.size} instructionChars=${instruction.length}"
        )
        var summary = runSummaryPass(protocol, config, systemPrompt, messages, instruction)
        if (summary.isBlank() && messages.isNotEmpty()) {
            Logger.w(LOG_TAG, "summary replay produced no text; retry with instruction only")
            summary = runSummaryPass(protocol, config, systemPrompt, emptyList(), instruction)
        }
        Logger.i(LOG_TAG, "summary done chars=${summary.length}")
        return summary
    }

    /**
     * 一次摘要请求：append 历史（可为空）后发送压缩指令，返回模型文本。
     * 失败返回空串，并把失败码 / HTTP 状态 / 响应体片段写进日志。
     */
    private suspend fun runSummaryPass(
        protocol: LlmProtocol,
        config: ResolvedLlmConfig,
        systemPrompt: String,
        replay: List<Message>,
        instruction: String,
    ): String {
        val endpoint = config.endpoint.ifBlank { protocolDefaultEndpointFallback(protocol) }
        val wireProtocol = wireProtocolFor(protocol)
        val session = Okia.open(wireProtocol) {
            this.endpoint = endpoint
            apiKey = config.apiKey
            model = config.model
            idleTimeoutSeconds = config.idleTimeoutSeconds ?: AgentSessionEngine.NO_IDLE_TIMEOUT_SECONDS
            retryPolicy = RetryPolicy(maxAttempts = config.retryMaxAttempts)
            // 重放的历史里可能带没有结果的 tool call（中断的回合），Responses API 会 400：
            // "No tool output found for tool call ..." —— 主会话靠这个 hook 补齐，摘要会话也要。
            hooks += fixIncompleteToolCallsHook
            hooks += toolPreviewHook
            maxTokens = config.maxTokens
            thinkingLevel = config.thinkingLevel
            proxy = config.proxy
            requestLogger = androidRequestLogger
            repetitionConfig = config.repetitionSensitivity.toRepetitionConfig()
        }
        try {
            var summary = ""
            var failure: String? = null
            var appendFailures = 0
            for (msg in replay) {
                if (runCatching { session.append(msg) }.isFailure) appendFailures++
            }
            if (appendFailures > 0) {
                Logger.w(
                    LOG_TAG,
                    "summary append failed count=$appendFailures replay=${replay.size}"
                )
            }
            session.send(
                text = instruction,
                options = TurnOptions(systemPrompt = systemPrompt),
            ) { event ->
                when (event) {
                    is TurnEvent.TurnCompleted -> summary = event.message.content
                        .filterIsInstance<ContentBlock.Text>()
                        .joinToString("\n") { it.text }

                    is TurnEvent.TurnFailed -> failure = describeFailure(event.error)
                    is TurnEvent.TurnAborted -> failure = "aborted cause=${event.cause}"
                    is TurnEvent.TurnIdleTimeout -> failure = "idle timeout"
                    else -> Unit
                }
            }
            failure?.let { Logger.w(LOG_TAG, "summary pass failed replay=${replay.size} reason=$it") }
            return summary
        } finally {
            session.close()
        }
    }

    /** 失败原因单行化：错误码 + HTTP 状态 + 响应体片段（okia 已把 body 放进 message）。 */
    private fun describeFailure(error: LLMError): String {
        val body = error.message.replace('\n', ' ').take(SUMMARY_ERROR_BODY_CHARS)
        return "code=${error.code} status=${error.statusCode ?: "-"} body=$body"
    }

    fun validateLlmConfig(config: RuntimeLlmConfig) {
        if (config.endpoint.isBlank() || config.model.isBlank()) {
            throw LlmConfigRequiredException()
        }
    }

    private val fixIncompleteToolCallsHook = object : Hooks {
        override suspend fun beforeSerialization(request: SerializationHolder) {
            val history = request.history
            val missing = countMissingToolResults(history)
            if (missing > 0) {
                Logger.i(LOG_TAG, "fixIncompleteToolCalls history=${history.size} missing=$missing")
            }
            val fixed = withMissingToolResultsFilled(history)
            if (fixed != history) {
                request.write(request.snapshot, fixed, "fix_incomplete_tool_calls")
                Logger.i(
                    LOG_TAG,
                    "fixIncompleteToolCalls patched ${fixed.size - history.size} results"
                )
            }
        }
    }

    private fun countMissingToolResults(history: List<Message>): Int {
        val answered =
            history.filterIsInstance<Message.ToolResult>().mapTo(mutableSetOf()) { it.callId }
        var missing = 0
        for (message in history) {
            if (message !is Message.Assistant) continue
            missing += message.message.content
                .filterIsInstance<ContentBlock.ToolCall>()
                .count { it.id !in answered }
        }
        return missing
    }

    private fun withMissingToolResultsFilled(history: List<Message>): List<Message> {
        val answered =
            history.filterIsInstance<Message.ToolResult>().mapTo(mutableSetOf()) { it.callId }
        if (answered.isEmpty() && history.none { it is Message.Assistant }) return history
        val patched = mutableListOf<Message>()
        var changed = false
        for (message in history) {
            patched += message
            if (message !is Message.Assistant) continue
            val missing = message.message.content
                .filterIsInstance<ContentBlock.ToolCall>()
                .filter { it.id !in answered }
            if (missing.isEmpty()) continue
            changed = true
            missing.forEach { call ->
                patched += Message.ToolResult(
                    callId = call.id,
                    toolName = call.name,
                    outcome = ToolCallOutcome.Failure(
                        message = TOOL_RESULT_MISSING,
                        content = TOOL_RESULT_MISSING,
                    ),
                )
            }
        }
        return if (changed) patched else history
    }

    private val killToolResourcesHook = object : Hooks {
        override suspend fun beforeStop(calls: List<ContentBlock.ToolCall>) {
            Logger.i(LOG_TAG, "beforeStop killing tool resources dispatchedCalls=${calls.size}")
            PyRuntime.kill()
            TerminalSessionPool.closeAll()
            SessionRegistry.clear()
        }
    }
}
