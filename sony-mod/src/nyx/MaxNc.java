package nyx;

import android.app.Activity;
import android.app.Application;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.sony.songpal.tandemfamily.message.DataType;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The MAX NC button. Sound Connect's own classes call the on... methods (see patch.py), and the
 * command goes out through Sound Connect's own sender, so its acks and retries still apply.
 */
public final class MaxNc {
    private static final String TAG = "MaxNc";
    /** The main screen, and the one each setting opens in. The launcher activity only forwards. */
    private static final List<String> SCREENS = Arrays.asList(
            "com.sony.songpal.mdr.vim.activity.MdrRemoteBaseActivity",
            "com.sony.songpal.mdr.vim.activity.MdrCardSecondLayerBaseActivity");
    private static final int MAX_REAPPLIES = 5;
    private static final long REAPPLY_WINDOW_MS = 20_000;

    // Sending blocks until the headphones ack, and the ack arrives on the reader thread: never
    // send from a hook.
    private static final ScheduledExecutorService WORKER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "max-nc");
                t.setDaemon(true);
                return t;
            });

    private static zl0.e sender;
    private static byte[] state;
    private static boolean hold;
    private static boolean reapplyQueued;
    private static int reapplies;
    private static long windowStart;

    private static WeakReference<TextView> button = new WeakReference<>(null);

    private MaxNc() {}

    // ---- hooks ----

    /** Sound Connect is about to send a command. */
    public static void onSend(zl0.e from, cm0.b message) {
        synchronized (MaxNc.class) {
            if (from == sender) return;
            sender = from;
            state = null;
            hold = false;
        }
        refresh();
    }

    public static void onClosed(zl0.e from) {
        synchronized (MaxNc.class) {
            if (from != sender) return;
            sender = null;
            state = null;
            hold = false;
        }
        refresh();
    }

    /** A message arrived from the headphones. */
    public static void onReceive(DataType type, byte[] p) {
        if (type != DataType.DATA_MDR || p == null || p.length == 0) return;
        if (p[0] != NcPayload.RET && p[0] != NcPayload.NOTIFY) return;
        if (!NcPayload.isNcState(p)) return;
        synchronized (MaxNc.class) {
            state = p.clone();
            if (hold && !NcPayload.isMax(p)) queueReapply();
        }
        refresh();
    }

    /** Sound Connect's process is starting. */
    public static void onApp(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) {
                if (!SCREENS.contains(a.getClass().getName())) return;
                try {
                    showButton(a);
                } catch (RuntimeException e) {
                    Log.e(TAG, "no button", e); // never take Sound Connect down with it
                }
            }
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {}
        });
    }

    // ---- sending ----

    public static void apply() {
        WORKER.execute(MaxNc::sendMax);
    }

    public static synchronized void setHold(boolean on) {
        hold = on;
        reapplies = 0;
    }

    public static synchronized boolean isHolding() {
        return hold;
    }

    public static synchronized boolean isMaxNow() {
        return state != null && NcPayload.isMax(state);
    }

    private static synchronized boolean isReady() {
        return sender != null && state != null;
    }

    private static void queueReapply() {
        if (reapplyQueued) return;
        long now = System.nanoTime() / 1_000_000;
        if (reapplies == 0 || now - windowStart > REAPPLY_WINDOW_MS) {
            windowStart = now;
            reapplies = 0;
        }
        if (++reapplies > MAX_REAPPLIES) {
            hold = false; // something keeps changing it back: stop fighting
            return;
        }
        reapplyQueued = true;
        WORKER.schedule(() -> {
            boolean go;
            synchronized (MaxNc.class) {
                reapplyQueued = false;
                go = hold && state != null && !NcPayload.isMax(state);
            }
            if (go) sendMax();
        }, 700, TimeUnit.MILLISECONDS);
    }

    private static void sendMax() {
        zl0.e to;
        byte[] now;
        synchronized (MaxNc.class) {
            to = sender;
            now = state;
        }
        if (to == null || now == null) return;
        try {
            to.l(new Raw(NcPayload.max(now)));
            // Ask for the state back: the button only says ON once the headphones say so.
            to.l(new Raw(new byte[] {NcPayload.GET, now[1]}));
        } catch (Exception e) {
            Log.w(TAG, "send failed", e);
        }
    }

    private static final class Raw implements cm0.b {
        private final byte[] payload;

        Raw(byte[] payload) { this.payload = payload; }

        @Override public byte a() { return payload[0]; }
        @Override public DataType b() { return DataType.DATA_MDR; }
        @Override public byte[] d() { return payload.clone(); }
    }

    // ---- button ----

    private static void refresh() {
        TextView v = button.get();
        if (v != null) v.post(() -> render(v));
    }

    private static void render(TextView v) {
        v.setAlpha(isReady() ? 1f : 0.6f);
        boolean max = isMaxNow(), holding = isHolding();
        v.setText(holding ? "MAX NC \u00b7 HOLD" : max ? "MAX NC \u00b7 ON" : "MAX NC");
        ((GradientDrawable) v.getBackground())
                .setColor(holding ? 0xFFD84315 : max ? 0xFF2E7D32 : 0xFF212121);
    }

    private static void showButton(Activity activity) {
        ViewGroup window = (ViewGroup) activity.getWindow().getDecorView();
        TextView v = window.findViewWithTag(TAG);
        if (v == null) v = addButton(activity, window);
        button = new WeakReference<>(v);
        render(v);
    }

    private static TextView addButton(Activity activity, ViewGroup window) {
        float dp = activity.getResources().getDisplayMetrics().density;
        TextView v = new TextView(activity);
        v.setTag(TAG);
        v.setTextColor(Color.WHITE);
        v.setTextSize(14);
        v.setGravity(Gravity.CENTER);
        v.setMinHeight((int) (48 * dp));
        v.setPadding((int) (20 * dp), 0, (int) (20 * dp), 0);
        v.setElevation(6 * dp);
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(24 * dp);
        pill.setStroke((int) dp, 0x66FFFFFF);
        v.setBackground(pill);

        v.setOnClickListener(x -> {
            if (!isReady()) {
                toast(activity, whyNot());
            } else if (isHolding()) {
                setHold(false);
                toast(activity, "Hold released");
            } else {
                apply();
            }
            render(v);
        });
        v.setOnLongClickListener(x -> {
            if (!isReady()) {
                toast(activity, whyNot());
                return true;
            }
            setHold(true);
            apply();
            toast(activity, "Holding max NC until you tap or disconnect");
            render(v);
            return true;
        });
        v.setOnTouchListener(new Drag());

        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        at.setMargins(0, 0, (int) (16 * dp), (int) (120 * dp));
        // On the window itself, because the app replaces everything in its content view.
        window.addView(v, at);
        return v;
    }

    private static synchronized String whyNot() {
        return sender == null ? "MAX NC: headphones not connected yet"
                : "MAX NC: connected, but no noise canceling status received yet";
    }

    private static void toast(Activity a, String text) {
        Toast.makeText(a, text, Toast.LENGTH_SHORT).show();
    }

    /** Lets the button be moved off whatever it covers; taps and long presses still work. */
    private static final class Drag implements View.OnTouchListener {
        private float downX, downY, startX, startY;
        private boolean dragging;

        @Override public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startX = v.getTranslationX();
                    startY = v.getTranslationY();
                    dragging = false;
                    return false;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                    int slop = ViewConfiguration.get(v.getContext()).getScaledTouchSlop();
                    if (!dragging && Math.hypot(dx, dy) > slop) {
                        dragging = true;
                        v.cancelLongPress();
                        v.setPressed(false);
                    }
                    if (!dragging) return false;
                    View parent = (View) v.getParent();
                    v.setTranslationX(clamp(startX + dx, -v.getLeft(), parent.getWidth() - v.getRight()));
                    v.setTranslationY(clamp(startY + dy, -v.getTop(), parent.getHeight() - v.getBottom()));
                    return true;
                case MotionEvent.ACTION_UP:
                    return dragging;
                default:
                    return false;
            }
        }

        private static float clamp(float x, float lo, float hi) {
            return Math.max(lo, Math.min(hi, x));
        }
    }
}
