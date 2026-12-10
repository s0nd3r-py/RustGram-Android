package me.s0nd3r.rustgram.botstudio

import me.s0nd3r.rustgram.botstudio.contract.BotAutoFix

enum class BotLanguage(
    val id: String,
    val displayName: String,
    val defaultEntryFile: String,
    val fileExtension: String,
    val supportsPip: Boolean,
    val requiresDownloadableRuntime: Boolean,
    val isBuiltInRunnable: Boolean
) {
    PYTHON(
        id = "python",
        displayName = "Python 3.12",
        defaultEntryFile = "main.py",
        fileExtension = ".py",
        supportsPip = true,
        requiresDownloadableRuntime = true,
        isBuiltInRunnable = true
    ),
    JAVASCRIPT(
        id = "js",
        displayName = "JavaScript (ES6+)",
        defaultEntryFile = "index.js",
        fileExtension = ".js",
        supportsPip = false,
        requiresDownloadableRuntime = false,
        isBuiltInRunnable = true
    ),
    RUST(
        id = "rust",
        displayName = "Rust (Template / Binary ABI)",
        defaultEntryFile = "main.rs",
        fileExtension = ".rs",
        supportsPip = false,
        requiresDownloadableRuntime = false,
        isBuiltInRunnable = false
    ),
    GO(
        id = "go",
        displayName = "Go (Template / Binary ABI)",
        defaultEntryFile = "main.go",
        fileExtension = ".go",
        supportsPip = false,
        requiresDownloadableRuntime = false,
        isBuiltInRunnable = false
    ),
    CPP(
        id = "cpp",
        displayName = "C++ (Template / Binary ABI)",
        defaultEntryFile = "main.cpp",
        fileExtension = ".cpp",
        supportsPip = false,
        requiresDownloadableRuntime = false,
        isBuiltInRunnable = false
    );

    companion object {
        @JvmStatic
        fun fromId(id: String?): BotLanguage {
            return entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: PYTHON
        }
    }
}

enum class BotRunState {
    STOPPED,
    STARTING,
    INSTALLING_DEPS,
    RUNNING,
    PAUSED,
    ERROR
}

data class BotProject(
    val id: String,
    val name: String,
    val username: String,
    val botUserId: Long = 0L,
    val language: BotLanguage = BotLanguage.PYTHON,
    val entryFile: String = language.defaultEntryFile,
    val autoRestart: Boolean = false,
    val pipPackages: List<String> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class BotLogEntry(
    val timestampMs: Long,
    val isError: Boolean,
    val text: String
)

data class BotRuntimeSnapshot(
    val botId: String,
    val state: BotRunState = BotRunState.STOPPED,
    val startedAtMs: Long = 0L,
    val lastExitCode: Int = 0,
    val errorSummary: String? = null,
    val missingPackage: String? = null,
    val autoFix: BotAutoFix? = null
)

enum class AiProviderKind(
    val id: String,
    val displayName: String,
    val defaultModel: String,
    val defaultEndpoint: String
) {
    OPENAI("openai", "OpenAI", "gpt-4o-mini", "https://api.openai.com/v1/chat/completions"),
    GEMINI("gemini", "Google Gemini", "gemini-2.5-flash", "https://generativelanguage.googleapis.com/v1beta/models"),
    CLAUDE("claude", "Anthropic Claude", "claude-3-5-sonnet-latest", "https://api.anthropic.com/v1/messages"),
    OPENROUTER("openrouter", "OpenRouter", "openai/gpt-4o-mini", "https://openrouter.ai/api/v1/chat/completions"),
    CUSTOM("custom", "Custom OpenAI-Compatible", "gpt-4o-mini", "");

    companion object {
        @JvmStatic
        fun fromId(id: String?): AiProviderKind {
            return entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: OPENAI
        }
    }
}
