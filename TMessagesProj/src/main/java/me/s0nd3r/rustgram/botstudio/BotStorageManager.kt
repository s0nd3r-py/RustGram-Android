package me.s0nd3r.rustgram.botstudio

import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.ApplicationLoader
import java.io.File
import java.util.UUID

/**
 * Manages isolated bot workspaces (`filesDir/bot_studio/bots/<botId>/{src,venv,data,logs}`).
 */
object BotStorageManager {

    private val ioLock = Any()

    @JvmStatic
    fun getRootDir(): File {
        return File(ApplicationLoader.getFilesDirFixed(), "bot_studio").apply { mkdirs() }
    }

    @JvmStatic
    fun getBotsDir(): File {
        return File(getRootDir(), "bots").apply { mkdirs() }
    }

    @JvmStatic
    fun getBotDir(botId: String): File = File(getBotsDir(), botId)

    @JvmStatic
    fun getSrcDir(botId: String): File = File(getBotDir(botId), "src").apply { mkdirs() }

    @JvmStatic
    fun getVenvDir(botId: String): File = File(getBotDir(botId), "venv").apply { mkdirs() }

    @JvmStatic
    fun getDataDir(botId: String): File = File(getBotDir(botId), "data").apply { mkdirs() }

    @JvmStatic
    fun getLogFile(botId: String): File {
        val dir = File(getBotDir(botId), "logs").apply { mkdirs() }
        return File(dir, "bot.log")
    }

    @JvmStatic
    fun listBots(): List<BotProject> {
        synchronized(ioLock) {
            val out = ArrayList<BotProject>()
            val dirs = getBotsDir().listFiles() ?: return out
            for (d in dirs) {
                if (!d.isDirectory) continue
                val meta = File(d, "meta.json")
                if (!meta.exists()) continue
                parseProject(meta)?.let { out.add(it) }
            }
            out.sortByDescending { it.updatedAtMs }
            return out
        }
    }

    @JvmStatic
    fun getBot(botId: String): BotProject? {
        synchronized(ioLock) {
            val meta = File(getBotDir(botId), "meta.json")
            if (!meta.exists()) return null
            return parseProject(meta)
        }
    }

    @JvmStatic
    fun createBot(
        name: String,
        username: String,
        token: String,
        language: BotLanguage,
        botUserId: Long = 0L
    ): BotProject {
        synchronized(ioLock) {
            val id = "bot_${System.currentTimeMillis().toString(36)}_${UUID.randomUUID().toString().take(6)}"
            val now = System.currentTimeMillis()
            val project = BotProject(
                id = id,
                name = name.trim(),
                username = username.trim().removePrefix("@"),
                botUserId = botUserId,
                language = language,
                entryFile = language.defaultEntryFile,
                autoRestart = false,
                pipPackages = emptyList(),
                createdAtMs = now,
                updatedAtMs = now
            )
            val botDir = getBotDir(id).apply { mkdirs() }
            getSrcDir(id)
            getVenvDir(id)
            getDataDir(id)
            writeStarterTemplate(project)
            saveBotMeta(project)
            BotSecretVault.saveBotToken(id, token)
            File(botDir, "logs").mkdirs()
            return project
        }
    }

    @JvmStatic
    fun saveBotMeta(project: BotProject) {
        synchronized(ioLock) {
            val dir = getBotDir(project.id).apply { mkdirs() }
            val meta = File(dir, "meta.json")
            val obj = JSONObject().apply {
                put("id", project.id)
                put("name", project.name)
                put("username", project.username)
                put("bot_user_id", project.botUserId)
                put("language", project.language.id)
                put("entry_file", project.entryFile)
                put("auto_restart", project.autoRestart)
                put("pip_packages", JSONArray(project.pipPackages))
                put("created_at", project.createdAtMs)
                put("updated_at", System.currentTimeMillis())
            }
            meta.writeText(obj.toString(2))
        }
    }

    @JvmStatic
    fun deleteBot(botId: String) {
        synchronized(ioLock) {
            BotSecretVault.removeBotToken(botId)
            getBotDir(botId).deleteRecursively()
        }
    }

    @JvmStatic
    fun listSourceFiles(botId: String): List<File> {
        synchronized(ioLock) {
            val src = getSrcDir(botId)
            val result = ArrayList<File>()
            src.walkTopDown()
                .filter { it.isFile }
                .sortedWith(compareBy<File> { it.name != getBot(botId)?.entryFile }.thenBy { it.relativeTo(src).path })
                .forEach { result.add(it) }
            return result
        }
    }

    @JvmStatic
    fun readSourceFile(botId: String, relativeName: String): String {
        synchronized(ioLock) {
            val target = safeResolveSrc(botId, relativeName) ?: return ""
            if (!target.exists() || !target.isFile) return ""
            return try {
                target.readText(Charsets.UTF_8)
            } catch (_: Throwable) {
                ""
            }
        }
    }

    @JvmStatic
    fun writeSourceFile(botId: String, relativeName: String, content: String): Boolean {
        synchronized(ioLock) {
            val target = safeResolveSrc(botId, relativeName) ?: return false
            return try {
                target.parentFile?.mkdirs()
                target.writeText(content, Charsets.UTF_8)
                getBot(botId)?.let { saveBotMeta(it.copy(updatedAtMs = System.currentTimeMillis())) }
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    @JvmStatic
    fun renameSourceFile(botId: String, oldRelative: String, newRelative: String): Boolean {
        synchronized(ioLock) {
            val oldFile = safeResolveSrc(botId, oldRelative) ?: return false
            val newFile = safeResolveSrc(botId, newRelative) ?: return false
            if (!oldFile.exists() || newFile.exists()) return false
            newFile.parentFile?.mkdirs()
            val ok = oldFile.renameTo(newFile)
            if (ok) {
                val bot = getBot(botId)
                if (bot != null && bot.entryFile == oldRelative) {
                    saveBotMeta(bot.copy(entryFile = newRelative))
                }
            }
            return ok
        }
    }

    @JvmStatic
    fun deleteSourceFile(botId: String, relativeName: String): Boolean {
        synchronized(ioLock) {
            val target = safeResolveSrc(botId, relativeName) ?: return false
            if (!target.exists()) return false
            return target.delete()
        }
    }

    @JvmStatic
    fun applyLineFix(botId: String, fileName: String, lineNumber: Int, newLineContent: String): Boolean {
        synchronized(ioLock) {
            val target = safeResolveSrc(botId, fileName) ?: return false
            if (!target.exists()) return false
            val lines = target.readText(Charsets.UTF_8).split("\n").toMutableList()
            if (lineNumber < 1 || lineNumber > lines.size) return false
            lines[lineNumber - 1] = newLineContent
            target.writeText(lines.joinToString("\n"), Charsets.UTF_8)
            return true
        }
    }

    @JvmStatic
    fun appendLogLine(botId: String, line: String) {
        synchronized(ioLock) {
            try {
                val lf = getLogFile(botId)
                if (lf.exists() && lf.length() > 512 * 1024L) {
                    val tail = lf.readLines().takeLast(400)
                    lf.writeText(tail.joinToString("\n") + "\n")
                }
                lf.appendText(line + "\n")
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun readPersistedLogs(botId: String): List<String> {
        synchronized(ioLock) {
            val lf = getLogFile(botId)
            if (!lf.exists()) return emptyList()
            return try {
                lf.readLines().takeLast(300)
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }

    @JvmStatic
    fun clearLogs(botId: String) {
        synchronized(ioLock) {
            try {
                getLogFile(botId).writeText("")
            } catch (_: Throwable) {
            }
        }
    }

    private fun safeResolveSrc(botId: String, relativeName: String): File? {
        val clean = relativeName.trim().removePrefix("/").replace("\\", "/")
        if (clean.isEmpty() || clean.contains("..")) return null
        val root = getSrcDir(botId).canonicalFile
        val target = File(root, clean).canonicalFile
        if (!target.path.startsWith(root.path)) return null
        return target
    }

    private fun parseProject(meta: File): BotProject? {
        return try {
            val obj = JSONObject(meta.readText(Charsets.UTF_8))
            val pkgsArr = obj.optJSONArray("pip_packages")
            val pkgs = ArrayList<String>()
            if (pkgsArr != null) {
                for (i in 0 until pkgsArr.length()) {
                    val s = pkgsArr.optString(i, "").trim()
                    if (s.isNotEmpty()) pkgs.add(s)
                }
            }
            val lang = BotLanguage.fromId(obj.optString("language", "python"))
            BotProject(
                id = obj.getString("id"),
                name = obj.optString("name", "My Bot"),
                username = obj.optString("username", ""),
                botUserId = obj.optLong("bot_user_id", 0L),
                language = lang,
                entryFile = obj.optString("entry_file", lang.defaultEntryFile),
                autoRestart = obj.optBoolean("auto_restart", false),
                pipPackages = pkgs,
                createdAtMs = obj.optLong("created_at", 0L),
                updatedAtMs = obj.optLong("updated_at", 0L)
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeStarterTemplate(project: BotProject) {
        val src = getSrcDir(project.id)
        when (project.language) {
            BotLanguage.PYTHON -> {
                File(src, "main.py").writeText(
                    """
                    import os
                    import logging
                    import telebot
                    from handlers import register_handlers

                    logging.basicConfig(level=logging.INFO)
                    TOKEN = os.environ.get("BOT_TOKEN", "")
                    if not TOKEN:
                        raise RuntimeError("BOT_TOKEN is not configured")

                    bot = telebot.TeleBot(TOKEN, parse_mode="HTML")
                    register_handlers(bot, ${'"'}${project.name.replace("\"", "'")}${'"'})

                    print("Bot is running and polling Telegram updates...")
                    bot.infinity_polling(timeout=20, long_polling_timeout=20)
                    """.trimIndent() + "\n"
                )
                File(src, "handlers.py").writeText(
                    """
                    from telebot import types

                    def register_handlers(bot, bot_title):
                        @bot.message_handler(commands=["start", "help"])
                        def send_welcome(message):
                            kb = types.InlineKeyboardMarkup()
                            kb.add(types.InlineKeyboardButton("Ping", callback_data="ping"))
                            bot.reply_to(
                                message,
                                f"<b>{bot_title}</b> запущен прямо в RustGram Bot Studio!\nНапиши что-нибудь или нажми Ping.",
                                reply_markup=kb,
                            )

                        @bot.callback_query_handler(func=lambda call: call.data == "ping")
                        def on_ping(call):
                            bot.answer_callback_query(call.id, "Pong!")
                            bot.send_message(call.message.chat.id, "Pong от RustGram Bot Studio!")

                        @bot.message_handler(func=lambda m: True)
                        def echo_all(message):
                            if message.text:
                                bot.reply_to(message, f"Эхо: {message.text}")
                    """.trimIndent() + "\n"
                )
                File(src, "requirements.txt").writeText("pyTelegramBotAPI\nrequests\n")
            }

            BotLanguage.JAVASCRIPT -> {
                File(src, "index.js").writeText(
                    """
                    const { setupBot } = require("./handlers.js");
                    const token = process.env.BOT_TOKEN;
                    if (!token) throw new Error("BOT_TOKEN is missing");

                    const bot = new TelegramBot(token);
                    setupBot(bot, ${JSONObject.quote(project.name)});

                    console.log("JS Bot started on RustGram Rhino engine...");
                    bot.startPolling();
                    """.trimIndent() + "\n"
                )
                File(src, "handlers.js").writeText(
                    """
                    function setupBot(bot, botTitle) {
                      bot.onCommand("start", function (msg) {
                        bot.sendMessage(
                          msg.chat.id,
                          "Привет! " + botTitle + " работает на JavaScript внутри RustGram."
                        );
                      });

                      bot.onCommand("ping", function (msg) {
                        bot.sendMessage(msg.chat.id, "Pong!");
                      });

                      bot.onText(function (msg) {
                        if (msg.text && !msg.text.startsWith("/")) {
                          bot.sendMessage(msg.chat.id, "Echo: " + msg.text);
                        }
                      });
                    }

                    module.exports = { setupBot };
                    """.trimIndent() + "\n"
                )
            }

            BotLanguage.RUST -> {
                File(src, "Cargo.toml").writeText(
                    """
                    [package]
                    name = "rustgram_user_bot"
                    version = "0.1.0"
                    edition = "2021"

                    [dependencies]
                    ureq = "2.10"
                    serde_json = "1"
                    """.trimIndent() + "\n"
                )
                File(src, "main.rs").writeText(
                    """
                    // Template for future native Rust binary/WASM target.
                    // Cross-compile with cargo-ndk and drop libbot.so via future ABI loader.
                    fn main() {
                        let token = std::env::var("BOT_TOKEN").expect("BOT_TOKEN");
                        println!("Rust bot scaffold ready (token len = {})", token.len());
                    }
                    """.trimIndent() + "\n"
                )
            }

            BotLanguage.GO -> {
                File(src, "go.mod").writeText("module rustgram_user_bot\n\ngo 1.22\n")
                File(src, "main.go").writeText(
                    """
                    package main

                    import (
                    	"fmt"
                    	"os"
                    )

                    func main() {
                    	token := os.Getenv("BOT_TOKEN")
                    	fmt.Printf("Go bot scaffold ready (token len=%d)\n", len(token))
                    }
                    """.trimIndent() + "\n"
                )
            }

            BotLanguage.CPP -> {
                File(src, "main.cpp").writeText(
                    """
                    #include <cstdlib>
                    #include <iostream>

                    int main() {
                        const char* token = std::getenv("BOT_TOKEN");
                        std::cout << "C++ bot scaffold ready (has token=" << (token != nullptr) << ")\n";
                        return 0;
                    }
                    """.trimIndent() + "\n"
                )
            }
        }
    }
}
