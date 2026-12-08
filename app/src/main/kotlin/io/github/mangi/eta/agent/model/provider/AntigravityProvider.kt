package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.auth.AntigravityAccount
import io.github.mangi.eta.agent.auth.AntigravityTurn
import io.github.mangi.eta.agent.runtime.AgentRunController
import org.json.JSONObject

internal object AntigravityProvider : AgentProviderClient {
    override val id = "antigravity"
    override val capabilities = ProviderCapabilities(
        endpoint = EndpointKind.ANTIGRAVITY,
        streamingText = true,
        streamingToolCalls = false,
        imageInput = false,
        toolResultImages = false,
        strictTools = false,
        parallelToolCalls = false,
    )

    override fun complete(
        request: ProviderRequest,
        runController: AgentRunController,
        onEvent: (ProviderEvent) -> Unit,
    ): ProviderResponse {
        val systemMessages = mutableListOf<String>()
        val turns = mutableListOf<AntigravityTurn>()
        for (index in 0 until request.messages.length()) {
            val message = request.messages.getJSONObject(index)
            val role = message.optString("role")
            val text = providerMessageText(message.opt("content"))
            if (role == "system") {
                if (text.isNotBlank()) systemMessages += text
            } else {
                turns += AntigravityTurn(role, text)
            }
        }

        if (request.purpose == ProviderRequestPurpose.TITLE_GENERATION) {
            return JSONObject()
                .put("role", "assistant")
                .put("content", synthesizeLocalTitle(turns))
                .put("finish_reason", "end_turn")
                .let(::ProviderResponse)
        }

        val configuredRules = request.config.systemPrompt.trim()
        val isChat = request.purpose == ProviderRequestPurpose.CHAT
        val userRules: String
        val remainingSystems: List<String>
        if (isChat && configuredRules.isNotEmpty() && systemMessages.firstOrNull()?.trim() == configuredRules) {
            userRules = configuredRules
            remainingSystems = systemMessages.drop(1)
        } else {
            userRules = if (isChat) configuredRules else ""
            remainingSystems = systemMessages
        }

        val systemPromptAppend = filterSystemPromptAppend(
            messages = remainingSystems,
            toolsDisabled = request.effectiveTools.length() == 0,
        )

        val reply = AntigravityAccount.chat(
            sessionKey = "${request.sessionId}:${request.purpose.name}",
            model = request.config.model,
            userRules = userRules,
            systemPromptAppend = systemPromptAppend,
            syncUserRules = isChat,
            turns = turns,
            controller = runController,
            onEvent = onEvent,
        )
        return JSONObject()
            .put("role", "assistant")
            .put("content", reply.content)
            .apply {
                if (reply.reasoningContent.isNotEmpty()) {
                    put("reasoning_content", reply.reasoningContent)
                }
            }
            .put("finish_reason", reply.finishReason)
            .let(::ProviderResponse)
    }

    private fun filterSystemPromptAppend(
        messages: List<String>,
        toolsDisabled: Boolean,
    ): String {
        if (!toolsDisabled) return messages.joinToString("\n\n")
        return messages.mapNotNull { raw ->
            val trimmed = raw.trim()
            when {
                trimmed.isEmpty() -> null
                trimmed.contains("你可以回答日常问题，也可以操作当前 Android 手机。") &&
                    trimmed.contains("当前配置的模型：") -> null
                trimmed.startsWith("需要补充读取托管搜索的来源页面时使用 fetch_url。") ||
                    trimmed.startsWith("查找公开网页使用本地 web_search，") -> null
                trimmed.startsWith("当任务包含互不依赖的多源取证、") -> null
                trimmed.startsWith("已启用 Skills 索引（仅元信息，正文按需加载）：") -> null
                trimmed.startsWith("持久记忆已启用。") -> extractMemoryCore(trimmed)
                else -> trimmed
            }
        }.joinToString("\n\n")
    }

    private fun extractMemoryCore(memoryPrompt: String): String? {
        val startTag = "<memory_core>"
        val endTag = "</memory_core>"
        val start = memoryPrompt.indexOf(startTag)
        val end = memoryPrompt.indexOf(endTag)
        if (start < 0 || end <= start) return null
        val content = memoryPrompt.substring(start + startTag.length, end).trim()
        if (content.isEmpty()) return null
        return "$startTag\n$content\n$endTag"
    }

    private fun synthesizeLocalTitle(turns: List<AntigravityTurn>): String {
        val raw = turns.lastOrNull { it.role == "user" }?.text.orEmpty()
        val lines = raw.lineSequence().map { it.trim() }.toList()
        val userText = lines.firstOrNull { it.startsWith("User:") }
            ?.removePrefix("User:")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != "[Sent image attachment]" }
        val assistantText = lines.firstOrNull { it.startsWith("Assistant:") }
            ?.removePrefix("Assistant:")
            ?.trim()
        val candidate = (userText ?: assistantText ?: lines.firstOrNull {
            it.isNotEmpty() && !it.startsWith("<")
        }).orEmpty()
        val cleaned = candidate
            .replace(Regex("^[#>\\-*\\d.\\s]+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('。', '.', '！', '!', '？', '?', '：', ':', ',', '，')
        if (cleaned.isEmpty()) return ""
        return if (cleaned.length <= 18) cleaned else cleaned.substring(0, 18).trim()
    }
}
