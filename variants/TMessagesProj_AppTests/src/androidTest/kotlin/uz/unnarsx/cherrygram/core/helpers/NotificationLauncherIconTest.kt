package uz.unnarsx.cherrygram.core.helpers

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.R
import org.telegram.ui.LauncherIconController.LauncherIcon
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig

/** Run on Android in CI: real drawable rasterization and NotificationCompat -> framework conversion. */
@RunWith(AndroidJUnit4::class)
class NotificationLauncherIconTest {
    private var originalClassic = false
    private fun IconCompat.requireBitmap(): Bitmap = requireNotNull(bitmap)

    @Before
    fun selectModernIcons() {
        originalClassic = CherrygramCoreConfig.oldNotificationIcon
        CherrygramCoreConfig.oldNotificationIcon = false
    }

    @After
    fun restorePreference() {
        CherrygramCoreConfig.oldNotificationIcon = originalClassic
    }

    @Test
    fun everyLauncherForegroundProducesVisibleWhiteAlphaMask() {
        for (launcher in LauncherIcon.values()) {
            val icon = CGResourcesHelper.getNotificationSmallIcon(launcher)
            assertEquals(IconCompat.TYPE_BITMAP, icon.type)
            val bitmap = icon.requireBitmap()
            assertEquals(AndroidUtilities.dp(24f), bitmap.width)
            assertEquals(bitmap.width, bitmap.height)
            var visible = 0
            var transparent = 0
            for (y in 0 until bitmap.height) {
                for (x in 0 until bitmap.width) {
                    val pixel = bitmap.getPixel(x, y)
                    if (Color.alpha(pixel) > 0) {
                        visible++
                        assertEquals(launcher.name, 0x00FFFFFF, pixel and 0x00FFFFFF)
                        // Adaptive foreground safe-zone padding must be removed, with a clear outer margin.
                        assertTrue(launcher.name, x > 0 && y > 0 && x < bitmap.width - 1 && y < bitmap.height - 1)
                    } else {
                        transparent++
                    }
                }
            }
            assertTrue(launcher.name, visible > bitmap.width)
            assertTrue(launcher.name, transparent > bitmap.width * bitmap.height / 2)
        }
    }

    @Test
    fun noxKeepsItsOwnSilhouetteAndCacheSwitchesWithForeground() {
        val plane = CGResourcesHelper.getNotificationSmallIcon(LauncherIcon.CHERRY).requireBitmap()
        val nox = CGResourcesHelper.getNotificationSmallIcon(LauncherIcon.NOX)
        assertFalse(plane.sameAs(nox.requireBitmap()))
        assertSame(nox, CGResourcesHelper.getNotificationSmallIcon(LauncherIcon.NOX))
        assertTrue(plane.sameAs(CGResourcesHelper.getNotificationSmallIcon(LauncherIcon.CHERRY).requireBitmap()))
        // Launcher background colors do not change the monochrome silhouette.
        assertTrue(plane.sameAs(CGResourcesHelper.getNotificationSmallIcon(LauncherIcon.WHITE_CHERRY).requireBitmap()))
    }

    @Test
    fun classicPreferenceOverridesAndCanReturnToSelectedSilhouette() {
        val modern = CGResourcesHelper.getNotificationSmallIcon(LauncherIcon.NOX).requireBitmap()
        CherrygramCoreConfig.oldNotificationIcon = true
        val classic = CGResourcesHelper.getNotificationSmallIcon(LauncherIcon.NOX)
        assertEquals(IconCompat.TYPE_RESOURCE, classic.type)
        assertEquals(R.drawable.notification, classic.resId)
        CherrygramCoreConfig.oldNotificationIcon = false
        assertTrue(modern.sameAs(CGResourcesHelper.getNotificationSmallIcon(LauncherIcon.NOX).requireBitmap()))
    }

    @Test
    fun frameworkSmallIconKeepsSelectedMaskWithoutReplacingChatAvatar() {
        val context = ApplicationLoader.applicationContext
        val avatar = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.MAGENTA)
        }
        val person = Person.Builder().setName("Channel")
            .setIcon(IconCompat.createWithBitmap(avatar)).build()
        val selected = CGResourcesHelper.getNotificationSmallIcon(LauncherIcon.NOX)
        val selectedBitmap = selected.requireBitmap()
        val notification = NotificationCompat.Builder(context, "icon_regression")
            .setSmallIcon(selected)
            .setLargeIcon(avatar)
            .setStyle(NotificationCompat.MessagingStyle(person).addMessage("Message", 1L, person))
            .build()
        val drawable = notification.smallIcon.loadDrawable(context)!!
        val rendered = Bitmap.createBitmap(selectedBitmap.width, selectedBitmap.height, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, rendered.width, rendered.height)
        drawable.draw(Canvas(rendered))
        assertTrue(selectedBitmap.sameAs(rendered))
        assertTrue(avatar.sameAs(notification.getLargeIcon().loadDrawable(context).let { large ->
            val result = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            large!!.setBounds(0, 0, 48, 48)
            large.draw(Canvas(result))
            result
        }))
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)!!
        assertTrue(avatar.sameAs(style.messages.single().person!!.icon!!.requireBitmap()))
    }
}
