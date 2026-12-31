package me.s0nd3r.rustgram.plugins

import android.graphics.Bitmap
import android.os.Looper
import me.s0nd3r.rustgram.core.RustPluginHookOutcome
import org.telegram.messenger.R
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Only copied to the disposable emulator build. Never sends a message or reads user data. */
object PluginProbe {
    private const val OK = "rg_probe_ok"
    private const val BROKEN = "rg_probe_bad"
    private const val PACK = "avd_icons"

    private fun <T : Any> waitFor(stage: String, start: ((T?) -> Unit) -> Unit): T {
        val ready = CountDownLatch(1)
        var value: T? = null
        start { value = it; ready.countDown() }
        check(ready.await(40, TimeUnit.SECONDS)) { "timeout $stage" }
        return checkNotNull(value) { "no result $stage" }
    }

    private fun <T : Any> worker(stage: String, task: () -> T): T {
        val result = waitFor<Result<T>>(stage) { PluginHost.async({ runCatching(task) }, it) }
        return result.getOrElse { throw IllegalStateException(stage, it) }
    }

    private fun source(id: String, body: String) = ("""
        __id__ = "$id"
        __name__ = "Plugin QA"
        __author__ = "QA"
        __description__ = "Offline fixture"
        __version__ = "1.0"
        from base_plugin import BasePlugin, HookResult, HookStrategy, MenuItemType, MenuItemData
        from ui.settings import Switch
        class Example(BasePlugin):
    """.trimIndent() + "\n" + body.trimIndent().prependIndent("    ") + "\n").toByteArray()

    private fun install(id: String, body: String) {
        val p = PluginHost.inspect(source(id, body))
        check(!p.replacing && p.metadata.getString("id") == id)
        check(!PluginHost.install(p).enabled)
    }

    @JvmStatic fun run(): String {
        check(Looper.myLooper() != Looper.getMainLooper())
        val start = android.os.SystemClock.elapsedRealtime()
        var inspected = start
        worker("enable") {
            install(OK, """
                def on_plugin_load(self):
                    from markdown_utils import parse_markdown
                    from extera_utils.text_formatting import parse_text
                    rich = parse_markdown('😀 *а _бв_ г*')
                    assert [(e.offset, e.length) for e in rich.entities] == [(3, 6), (5, 2)]
                    assert parse_text('😀 <b>Да</b>')['entities'][0].offset == 3
                    assert self.enabled and not self.stop_event.is_set() and self.requirements == []
                    records = []
                    self.logger.add_handler(records.append)
                    self.log('тест')
                    assert [r.message for r in records] == ['тест']
                    self.add_on_send_message_hook(priority=40)
                    self.add_menu_item(MenuItemData(MenuItemType.MAIN_MENU, 'Demo', self.menu))
                def menu(self, ctx): pass
                def changed(self, value):
                    if not value: self.clear_menus()
                def create_settings(self):
                    assert self.initialized
                    return [Switch('enabled', 'On', True, on_change=self.changed)]
                def on_send_message_hook(self, account, params):
                    params.message = '✅ ' + params.message
                    return HookResult(strategy=HookStrategy.MODIFY_FINAL, params=params)
            """)
            inspected = android.os.SystemClock.elapsedRealtime()
            check(PluginHost.toggle(OK, true))
            check(PluginHost.menus("main_menu").any { it.pluginId == OK })
        }
        val loaded = android.os.SystemClock.elapsedRealtime()
        worker("settings") {
            val page = checkNotNull(PluginHost.settings(OK, emptyList()))
            check(page.getJSONArray("rows").getJSONObject(0).getBoolean("value"))
            checkNotNull(PluginHost.settings(OK, emptyList(), "change", page.getInt("revision"), 0, false))
            check(PluginHost.menus("main_menu").none { it.pluginId == OK })
            val digest = checkNotNull(PluginHost.installed(OK)).digest
            check(!PluginHost.toggle(OK, false, "stale"))
            check(!PluginHost.reload(OK, "stale"))
            check(PluginHost.reload(OK, digest))
            check(PluginHost.menus("main_menu").count { it.pluginId == OK } == 1)
            check(PluginHost.toggle(OK, false))
            check(PluginHost.menus("main_menu").none { it.pluginId == OK })
            check(PluginHost.toggle(OK, true))
            val again = checkNotNull(PluginHost.settings(OK, emptyList()))
            check(!again.getJSONArray("rows").getJSONObject(0).getBoolean("value"))
        }
        worker("isolation") {
            install(BROKEN, """
                def on_plugin_load(self):
                    raise RuntimeError('synthetic load error')
            """)
            check(!PluginHost.toggle(BROKEN, true))
            check(PluginHost.failed(BROKEN))
        }
        val outcome = waitFor<RustPluginHookOutcome>("send") { done ->
            check(PluginHost.send(0, 800100L, "Ада") { done(it) })
        }
        check(outcome.modified && !outcome.cancelled && outcome.text == "✅ Ада")
        worker("remove") {
            check(PluginHost.remove(BROKEN))
            check(PluginHost.remove(OK))
            check(PluginHost.menus("main_menu").none { it.pluginId == OK })
        }
        return "settings-persisted-error-isolated-hook-ok-inspect-${inspected - start}ms-enable-${loaded - inspected}ms"
    }

    @JvmStatic fun icons(): String {
        check(Looper.myLooper() != Looper.getMainLooper())
        val original = CherrygramAppearanceConfig.iconReplacement
        check(IconPacks.activeId == null)
        val resource = R.drawable.msg_search
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            zip.putNextEntry(ZipEntry("metadata.json"))
            zip.write("""{"packId":"avd_icons","packName":"Probe","author":"QA","version":"1.0","icons":{"msg_search":"icons/search.png"}}""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("icons/search.png"))
            val art = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            art.eraseColor(0xff007aff.toInt())
            check(art.compress(Bitmap.CompressFormat.PNG, 100, zip))
            art.recycle()
            zip.closeEntry()
        }
        val p = waitFor<IconPacks.Preview>("preview") { IconPacks.preview(archive.toByteArray(), it) }
        check(p.sample.size == 1 && !p.replacing && p.info.id == PACK)
        check(waitFor<Boolean>("install") { IconPacks.install(p, it) })
        check(IconPacks.activeId == PACK && IconPacks.bitmap(resource) != null)
        check(waitFor<Boolean>("default") { IconPacks.select(null, original, it) })
        check(IconPacks.activeId == null && IconPacks.bitmap(resource) == null)
        check(waitFor<Boolean>("reselect") { IconPacks.select(PACK, null, it) })
        check(IconPacks.activeId == PACK && IconPacks.bitmap(resource) != null)
        check(waitFor<Boolean>("delete") { IconPacks.remove(PACK, it) })
        check(IconPacks.activeId == null && IconPacks.bitmap(resource) == null)
        check(waitFor<List<IconPacks.Info>>("list") { IconPacks.list(it) }.none { it.id == PACK })
        return "preview-apply-restore-delete-ok"
    }
}
