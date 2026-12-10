package me.s0nd3r.rustgram.botstudio

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.Utilities
import java.util.concurrent.TimeUnit

/**
 * BYOK (Bring Your Own Key) AI assistant that generates or refines multi-file Telegram bot code.
 */
object BotAiAssistant {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    data class GeneratedFile(val fileName: String, val content: String)

    @JvmStatic
    fun generateBotCodeAsync(
        project: BotProject,
        existingFiles: Map<String, String>,
        userPrompt: String,
        callback: (ok: Boolean, files: List<GeneratedFile>, summary: String) -> Unit
    ) {
        val apiKey = BotSecretVault.getAiApiKey()
        val provider = BotSecretVault.getAiProvider()
        val model = BotSecretVault.getAiModel()
        val endpoint = BotSecretVault.getAiEndpoint()

        if (apiKey.isBlank()) {
            callback(false, emptyList(), "Укажите API-ключ ИИ в настройках Bot Studio")
            return
        }

        Utilities.globalQueue.postRunnable {
            try {
                val systemPrompt = buildSystemPrompt(project)
                val fullUserPrompt = buildUserPrompt(project, existingFiles, userPrompt)
                val rawResponse = when (provider) {
                    AiProviderKind.GEMINI -> callGemini(apiKey, model, systemPrompt, fullUserPrompt)
                    AiProviderKind.CLAUDE -> callClaude(apiKey, model, systemPrompt, fullUserPrompt)
                    else -> callOpenAiCompatible(endpoint.ifEmpty { provider.defaultEndpoint }, apiKey, model, systemPrompt, fullUserPrompt, provider == AiProviderKind.OPENROUTER)
                }
                val parsed = parseFileBlocks(rawResponse, project.entryFile)
                if (parsed.isEmpty()) {
                    AndroidUtilities.runOnUIThread {
                        callback(false, emptyList(), "ИИ не вернул файлы в нужном формате")
                    }
                } else {
                    AndroidUtilities.runOnUIThread {
                        callback(true, parsed, "Сгенерировано файлов: ${parsed.size}")
                    }
                }
            } catch (t: Throwable) {
                AndroidUtilities.runOnUIThread {
                    callback(false, emptyList(), t.message ?: "Ошибка запроса к ИИ")
                }
            }
        }
    }

    private fun buildSystemPrompt(project: BotProject): String {
        val langHint = if (project.language == BotLanguage.PYTHON) {
            "Python 3.11 using pyTelegramBotAPI (`import telebot`) or python-telegram-bot, reading token from `os.environ.get('BOT_TOKEN')`."
        } else {
            "JavaScript ES6+ using built-in `TelegramBot(process.env.BOT_TOKEN)` (onCommand, onText, sendMessage, startPolling) and CommonJS `require`."
        }
        return """
            You are an expert Telegram Bot developer inside RustGram Bot Studio.
            Generate clean, modular, production-ready bot code in $langHint
            NEVER hardcode any real bot token — always read BOT_TOKEN from environment (`os.environ["BOT_TOKEN"]` or `process.env.BOT_TOKEN`).
            Output files using STRICT markers like:
            <<<FILE: ${project.entryFile}>>>
            ...file code...
            <<<END_FILE>>>
            If you need extra libraries in Python, also output <<<FILE: requirements.txt>>> with one package per line.
            Do NOT wrap code inside markdown ``` fences inside the markers.
        """.trimIndent()
    }

    private fun buildUserPrompt(project: BotProject, files: Map<String, String>, prompt: String): String {
        val sb = StringBuilder()
        sb.append("Bot Name: ").append(project.name).append(" (@").append(project.username).append(")\n")
        sb.append("Language: ").append(project.language.displayName).append("\n\n")
        if (files.isNotEmpty()) {
            sb.append("Current project files:\n")
            for ((name, content) in files) {
                sb.append("<<<FILE: ").append(name).append(">>>\n")
                sb.append(content.take(4000)).append("\n<<<END_FILE>>>\n")
            }
        }
        sb.append("\nTask:\n").append(prompt)
        return sb.toString()
    }

    private fun callOpenAiCompatible(
        endpoint: String,
        apiKey: String,
        model: String,
        system: String,
        user: String,
        isOpenRouter: Boolean
    ): String {
        val body = JSONObject().apply {
            put("model", model)
            put("temperature", 0.3)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", user))
            })
        }
        val reqBuilder = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (isOpenRouter) {
            reqBuilder.header("HTTP-Referer", "https://github.com/s0nd3r-py/RustGram-Android")
            reqBuilder.header("X-Title", "RustGram Bot Studio")
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("AI HTTP ${resp.code}: ${raw.take(240)}")
            }
            val root = JSONObject(raw)
            return root.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        }
    }

    private fun callGemini(apiKey: String, model: String, system: String, user: String): String {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        val body = JSONObject().apply {
            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", user)))))
        }
        val req = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Gemini HTTP ${resp.code}: ${raw.take(240)}")
            }
            val root = JSONObject(raw)
            return root.getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
                .getJSONArray("parts").getJSONObject(0).getString("text")
        }
    }

    private fun callClaude(apiKey: String, model: String, system: String, user: String): String {
        val body = JSONObject().apply {
            put("model", model)
            put("max_tokens", 4096)
            put("system", system)
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
        }
        val req = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Claude HTTP ${resp.code}: ${raw.take(240)}")
            }
            val root = JSONObject(raw)
            return root.getJSONArray("content").getJSONObject(0).getString("text")
        }
    }

    private fun parseFileBlocks(raw: String, fallbackEntry: String): List<GeneratedFile> {
        val out = ArrayList<GeneratedFile>()
        val blockRegex = Regex("""<<<FILE:\s*([^>\n]+)>>>\s*\n([\s\S]*?)<<<END_FILE>>>""")
        for (m in blockRegex.findAll(raw)) {
            val fname = m.groupValues[1].trim()
            val content = m.groupValues[2].trim('\r', '\n') + "\n"
            if (fname.isNotEmpty() && !fname.contains("..")) {
                out.add(GeneratedFile(fname, content))
            }
        }
        if (out.isEmpty() && raw.isNotBlank()) {
            val cleaned = raw
                .replace(Regex("^```[a-zA-Z0-9]*\\n"), "")
                .replace(Regex("\\n```\\s*$"), "")
                .trim()
            if (cleaned.isNotEmpty()) {
                out.add(GeneratedFile(fallbackEntry, cleaned + "\n"))
            }
        }
        return out
    }
}
