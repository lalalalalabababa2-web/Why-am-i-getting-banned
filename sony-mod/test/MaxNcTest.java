import com.sony.songpal.tandemfamily.mdr.CommandTableSet;
import nyx.MaxNc;
import nyx.NcPayload;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/** Runs the patched Sony sender and parser on a desktop JVM against fake headphones. */
public class MaxNcTest {
    /** Acks everything, keeps the NC state it is given, and reports it when asked. */
    static class FakeHeadphones implements wl0.f {
        byte[] state;
        final List<byte[]> received = new ArrayList<>();
        final BlockingQueue<byte[]> toApp = new LinkedBlockingQueue<>();
        volatile bm0.a app;
        byte seq;

        FakeHeadphones(byte[] state) { this.state = state; }

        public void I(wl0.a a) {}
        public void S0() {}
        public void T(bm0.a a) { app = a; }
        public int m0() { return 1000; }
        public void close() {}
        public void start() {
            Thread t = new Thread(() -> {
                try { while (true) { byte[] f = toApp.take(); app.write(f, 0, f.length); } }
                catch (Exception e) { e.printStackTrace(); }
            });
            t.setDaemon(true);
            t.start();
        }

        public synchronized void write(byte[] frame) {
            byte[] b = mo0.b.b(Arrays.copyOfRange(frame, 1, frame.length - 1));
            if (b[0] == 1) return; // the app's ack
            byte[] p = Arrays.copyOfRange(b, 6, b.length - 1);
            received.add(p);
            toApp.add(frame((byte) 1, (byte) (1 - b[1]), new byte[0]));
            if (p[0] == NcPayload.SET) { state = p.clone(); state[0] = NcPayload.RET; say(NcPayload.NOTIFY); }
            if (p[0] == NcPayload.GET) say(NcPayload.RET);
        }

        synchronized void say(byte command) {
            byte[] p = state.clone();
            p[0] = command;
            toApp.add(frame((byte) 12, seq, p));
            seq = (byte) (1 - seq);
        }

        static byte[] frame(byte type, byte seq, byte[] p) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            o.write(type); o.write(seq); o.write(0); o.write(0); o.write(0); o.write(p.length);
            o.write(p, 0, p.length);
            int sum = 0;
            for (byte x : o.toByteArray()) sum += x & 255;
            o.write(sum);
            byte[] body = mo0.b.a(o.toByteArray());
            o.reset();
            o.write(62); o.write(body, 0, body.length); o.write(60);
            return o.toByteArray();
        }

        synchronized long sets() { return received.stream().filter(p -> p[0] == NcPayload.SET).count(); }
    }

    static zl0.e connect(FakeHeadphones h) throws Exception {
        Class<?> threads = Class.forName("com.sony.songpal.util.t");
        Object t = Proxy.newProxyInstance(threads.getClassLoader(), new Class<?>[] {threads}, (x, m, a) -> null);
        wl0.g events = (wl0.g) Proxy.newProxyInstance(threads.getClassLoader(), new Class<?>[] {wl0.g.class}, (x, m, a) -> null);
        zl0.e e = (zl0.e) zl0.e.class.getConstructors()[0]
                .newInstance(CommandTableSet.TABLE_SET_2, h, "00:00:00:00:00:00", events, t);
        e.start();
        return e;
    }

    static void check(boolean ok, String what) {
        System.out.println((ok ? "ok    " : "FAIL  ") + what);
        if (!ok) System.exit(1);
    }

    static void until(java.util.function.BooleanSupplier c, String what) throws Exception {
        for (int i = 0; i < 300 && !c.getAsBoolean(); i++) Thread.sleep(10);
        check(c.getAsBoolean(), what);
    }

    static byte[] b(int... v) { byte[] r = new byte[v.length]; for (int i = 0; i < r.length; i++) r[i] = (byte) v[i]; return r; }

    /** A Sony request, as the app sends on connecting. */
    static cm0.b ask(int layout) throws Exception {
        for (Class<?> c : dn0.b.class.getDeclaredClasses()) for (var m : c.getMethods())
            if (m.getName().equals("f") && m.getParameterCount() == 1 && m.getReturnType() == dn0.b.class)
                return (cm0.b) m.invoke(c.getConstructor().newInstance(),
                        com.sony.songpal.tandemfamily.message.mdr.v2.table1.ncasm.param.NcAsmInquiredType.fromByteCode((byte) layout));
        throw new AssertionError("no builder");
    }

    public static void main(String[] x) throws Exception {
        // every layout: start in ambient mode, and Sony's own validator must accept the command
        byte[][] ambient = {
            b(0x67, 1, 1, 0, 0), b(0x67, 17, 1, 1, 0, 0, 1), b(0x67, 18, 1, 1, 0, 0, 1), b(0x67, 19, 1, 1, 0, 1, 12),
            b(0x67, 20, 1, 1, 0, 1, 12), b(0x67, 21, 1, 1, 1, 3, 0, 12), b(0x67, 22, 1, 1, 1, 1, 0, 12),
            b(0x67, 23, 1, 1, 1, 1, 12), b(0x67, 24, 1, 1, 1, 0, 12), b(0x67, 25, 1, 1, 1, 0, 12, 1, 2)};
        for (byte[] s : ambient) {
            byte[] m = NcPayload.max(s);
            Object sony;
            try {
                Class<?> k = null;
                for (Class<?> c : dn0.z0.class.getDeclaredClasses()) if (c.getName().endsWith("$b")) k = c;
                var ctor = k.getDeclaredConstructor(); ctor.setAccessible(true);
                java.lang.reflect.Method parse = null;
                for (var c : k.getDeclaredMethods()) if (c.getName().equals("e") && c.getReturnType() == dn0.z0.class) parse = c;
                parse.setAccessible(true);
                sony = parse.invoke(ctor.newInstance(), (Object) m);
            } catch (InvocationTargetException e) { sony = null; }
            // Sony's parser has no case for 17, only its sender does: ask that layout's own check
            if (s[1] == 17 && fn0.o.d(m)) sony = m;
            check(NcPayload.isNcState(s) && !NcPayload.isMax(s) && NcPayload.isMax(m) && sony != null,
                    "layout " + s[1] + " -> " + Arrays.toString(m) + " accepted by Sony's validator");
        }
        check(!NcPayload.isNcState(b(0x67, 48, 1)) && !NcPayload.isNcState(b(0x67, 34, 1, 1, 0, 5))
                && !NcPayload.isNcState(b(0x67, 23, 1, 1, 1)), "toggle, ambient-only and cut-short messages ignored");

        // the whole path, on the layout with only a mode
        FakeHeadphones h = new FakeHeadphones(b(0x67, 23, 1, 1, 1, 1, 12));
        zl0.e e = connect(h);
        MaxNc.apply(); Thread.sleep(100);
        check(h.received.isEmpty(), "nothing sent before the headphones report a state");
        e.l(ask(23)); Thread.sleep(200);
        check(!MaxNc.isMaxNow(), "ambient mode seen");
        MaxNc.apply();
        until(MaxNc::isMaxNow, "button -> headphones confirm max");
        check(Arrays.equals(h.state, b(0x67, 23, 1, 1, 0, 1, 12)), "ambient level kept: " + Arrays.toString(h.state));

        // hold
        MaxNc.setHold(true);
        synchronized (h) { h.state = b(0x67, 23, 1, 1, 1, 0, 9); h.say(NcPayload.NOTIFY); }
        Thread.sleep(200);
        check(!MaxNc.isMaxNow(), "headphones switched to ambient");
        until(MaxNc::isMaxNow, "hold put it back");
        for (int i = 0; i < 8 && MaxNc.isHolding(); i++) {
            synchronized (h) { h.state = b(0x67, 23, 1, 1, 1, 0, 9); h.say(NcPayload.NOTIFY); }
            Thread.sleep(950);
        }
        check(!MaxNc.isHolding(), "hold gives up when something keeps changing it");
        check(h.sets() == 6, "sent 1 + 5 commands: " + h.sets());

        MaxNc.setHold(true);
        e.U0();
        check(!MaxNc.isHolding() && !MaxNc.isMaxNow(), "disconnect clears hold and state");
        System.exit(0);
    }
}
