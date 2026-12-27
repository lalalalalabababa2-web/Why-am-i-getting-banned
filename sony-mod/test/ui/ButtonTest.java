import static org.junit.Assert.*;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.sony.songpal.mdr.vim.activity.*;
import com.sony.songpal.tandemfamily.message.DataType;

import nyx.MaxNc;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowToast;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class ButtonTest {
    static TextView find(Activity a) { return a.getWindow().getDecorView().findViewWithTag("MaxNc"); }

    static void report(int mode) {
        MaxNc.onReceive(DataType.DATA_MDR, new byte[] {0x67, 23, 1, 1, (byte) mode, 0, 10});
        ShadowLooper.idleMainLooper();
    }

    @Test public void followsTheAppFromLauncherToMainToSettingScreen() throws Exception {
        MaxNc.onApp(RuntimeEnvironment.getApplication());

        ActivityController<MdrMainActivity> launcher = Robolectric.buildActivity(MdrMainActivity.class).setup();
        assertNull("not on the launcher", find(launcher.get()));
        launcher.pause().stop().destroy();

        ActivityController<MdrRemoteBaseActivity> main = Robolectric.buildActivity(MdrRemoteBaseActivity.class).setup();
        TextView b = find(main.get());
        assertNotNull("on the main screen", b);
        assertEquals(View.VISIBLE, b.getVisibility());
        ViewGroup window = (ViewGroup) main.get().getWindow().getDecorView();
        assertSame("on top", b, window.getChildAt(window.getChildCount() - 1));

        b.performClick();
        assertEquals("MAX NC: headphones not connected yet", ShadowToast.getTextOfLatestToast());

        // a connection: only its identity matters here
        java.lang.reflect.Field f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        f.setAccessible(true);
        zl0.e link = (zl0.e) ((sun.misc.Unsafe) f.get(null)).allocateInstance(zl0.e.class);
        MaxNc.onSend(link, null);
        ShadowLooper.idleMainLooper();
        b.performClick();
        assertTrue(ShadowToast.getTextOfLatestToast().contains("no noise canceling status"));

        report(1);
        assertEquals("MAX NC", b.getText().toString());
        report(0);
        assertEquals("MAX NC \u00b7 ON", b.getText().toString());

        // opening a setting and coming back
        main.pause();
        ActivityController<MdrCardSecondLayerBaseActivity> card = Robolectric.buildActivity(MdrCardSecondLayerBaseActivity.class).setup();
        TextView c = find(card.get());
        assertEquals("MAX NC \u00b7 ON", c.getText().toString());
        card.pause().stop().destroy();
        main.resume();
        report(1);
        assertSame("one button only", b, find(main.get()));
        assertEquals("MAX NC", b.getText().toString());

        MaxNc.onClosed(link);
        ShadowLooper.idleMainLooper();
        assertTrue(b.getAlpha() < 1f);
    }
}
