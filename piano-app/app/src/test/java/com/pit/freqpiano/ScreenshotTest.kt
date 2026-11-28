package com.pit.freqpiano

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Запускает настоящий экран приложения (Robolectric) и проверяет, что он строится
 * и открывает все диалоги без падений. С -Pscreenshots=папка сохраняет PNG для магазина.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w640dp-h360dp-land-xxhdpi")
class ScreenshotTest {
    private val outDir = System.getProperty("screenshots.dir").orEmpty()

    private fun prefill(seq: String) {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("tuning", Context.MODE_PRIVATE).edit()
            .putString("seq", seq)
            .putInt("firstWhite", 7)
            .putInt("visibleWhite", 15)
            .commit()
    }

    private fun findButton(v: View, text: String): Button? {
        if (v is Button && v.text.toString().startsWith(text)) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findButton(v.getChildAt(i), text)?.let { return it }
        return null
    }

    private fun snapshot(v: View): Bitmap {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        return b
    }

    private fun save(name: String, b: Bitmap) {
        if (outDir.isEmpty()) return
        File(outDir).mkdirs()
        File(outDir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Экран + открытый диалог поверх (с затемнением). */
    private fun withDialog(screen: View, d: Dialog): Bitmap {
        val base = snapshot(screen)
        val c = Canvas(base)
        c.drawColor(Color.argb(150, 0, 0, 0))
        val dv = d.window!!.decorView
        val dialogBmp = snapshot(dv)
        c.drawBitmap(dialogBmp, ((base.width - dv.width) / 2f), ((base.height - dv.height) / 2f), null)
        return base
    }

    private fun idle() = ShadowLooper.idleMainLooper()

    @Test fun screens() {
        // мелодия «В лесу родилась ёлочка» на клавишах (0 = C3)
        val melody = listOf(12 to 400, 21 to 400, 21 to 400, 19 to 400, 21 to 400, 17 to 400, 12 to 400, 12 to 400,
            12 to 400, 21 to 400, 21 to 400, 22 to 400, 19 to 400, 24 to 800)
        prefill(melody.joinToString(";") { "${it.first},,${it.second},1.0" })

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = controller.get()
        val root = act.window.decorView
        idle()
        assertTrue(root.width > 0)

        // нажимаем аккорд, как пальцами
        val piano = findPiano(root)!!
        org.robolectric.Shadows.shadowOf(act.application).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        listOf(12, 16, 19).forEach { piano.setLit(it, true); piano.listener!!.onKeyDown(it) }
        idle()
        save("1_keyboard", snapshot(root))
        listOf(12, 16, 19).forEach { piano.setLit(it, false); piano.listener!!.onKeyUp(it) }
        idle()

        fun dialog(button: String, name: String) {
            val b = findButton(root, button)
            assertNotNull("кнопка $button", b)
            b!!.performClick()
            idle()
            val d = ShadowDialog.getLatestDialog()
            assertNotNull("диалог $button", d)
            assertTrue(d.isShowing)
            save(name, withDialog(root, d))
            d.dismiss()
            idle()
        }
        dialog("ƒ(n)", "2_function")
        dialog("🎤", "3_microphone")
        dialog("♪", "4_instruments")
        dialog("⏱", "5_speed")
        dialog("💾", "6_export")
        dialog("📁", "7_projects")
        dialog("ⓘ", "8_about")
        dialog("⟲", "9_reset")
        controller.pause().stop().destroy()
    }

    private fun findPiano(v: View): PianoView? {
        if (v is PianoView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findPiano(v.getChildAt(i))?.let { return it }
        return null
    }
}
