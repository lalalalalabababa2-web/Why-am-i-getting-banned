package app.offlineai.chat

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.offlineai.chat.data.Disguise
import app.offlineai.chat.ui.AskWidget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The home screen widget, and where a photo from the camera app is saved. */
@RunWith(AndroidJUnit4::class)
class WidgetTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as App

    @Test
    fun theWidgetIsOfferedAndDraws() {
        val providers = AppWidgetManager.getInstance(app).getInstalledProvidersForPackage(app.packageName, null)
        assertTrue("offered: ${providers.map { it.provider }}", providers.any { it.provider.className == AskWidget::class.java.name })
        var root: View? = null
        inst.runOnMainSync { root = AskWidget.views(app).apply(app, FrameLayout(app)) }
        val v = root as ViewGroup
        for (id in listOf(R.id.widget_ask, R.id.widget_talk, R.id.widget_picture)) {
            val b = v.findViewById<View>(id)
            assertNotNull("button $id", b)
            assertTrue("button $id can be tapped", b.hasOnClickListeners())
        }
    }

    @Test
    fun hiddenAsAGameTheWidgetGoes() {
        val pm = app.packageManager
        val widget = ComponentName(app, AskWidget::class.java)
        try {
            Disguise.apply(app, true)
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(widget))
        } finally {
            Disguise.apply(app, false)
        }
        val now = pm.getComponentEnabledSetting(widget)
        assertTrue("on again: $now", now == PackageManager.COMPONENT_ENABLED_STATE_ENABLED || now == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
    }

    @Test
    fun theCameraAppHasSomewhereToSaveThePhoto() {
        val f = File(File(app.cacheDir, "camera").apply { mkdirs() }, "photo-test.jpg")
        val uri = FileProvider.getUriForFile(app, app.packageName + ".files", f)
        assertEquals("content", uri.scheme)
        // the camera app writes through it
        app.contentResolver.openOutputStream(uri)!!.use { it.write(byteArrayOf(1, 2, 3)) }
        assertEquals(3L, f.length())
        f.delete()
    }
}
