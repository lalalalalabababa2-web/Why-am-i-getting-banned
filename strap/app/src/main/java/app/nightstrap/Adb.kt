package app.nightstrap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Nightstrap's own ADB client. Android's Wireless debugging (Android 11+) lets an app on the
 * phone pair with it once, with a six-digit code, and then run shell commands as the adb shell
 * user: the same access Shizuku gives, without the Shizuku app or root.
 */
class AdbManager private constructor(ctx: Context) : AbsAdbConnectionManager() {
    private val privateKey: PrivateKey
    private val certificate: Certificate

    init {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(10, TimeUnit.SECONDS)
        val dir = File(ctx.filesDir, "adb").apply { mkdirs() }
        val keyFile = File(dir, "key.pk8")
        val certFile = File(dir, "cert.der")
        val loaded = runCatching {
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes())) to
                CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certFile.readBytes()))
        }.getOrNull()
        if (loaded != null) {
            privateKey = loaded.first
            certificate = loaded.second
        } else {
            val (k, c) = generate()
            keyFile.writeBytes(k.encoded)
            certFile.writeBytes(c.encoded)
            privateKey = k
            certificate = c
        }
    }

    override fun getPrivateKey(): PrivateKey = privateKey
    override fun getCertificate(): Certificate = certificate
    override fun getDeviceName(): String = "Nightstrap"

    companion object {
        @Volatile private var instance: AdbManager? = null

        fun get(ctx: Context): AdbManager = instance ?: synchronized(this) {
            instance ?: AdbManager(ctx.applicationContext).also { instance = it }
        }

        /** Forgets the key, so the next pairing starts fresh. */
        fun reset(ctx: Context) = synchronized(this) {
            runCatching { instance?.close() }
            instance = null
            File(ctx.filesDir, "adb").deleteRecursively()
        }

        /** An RSA key and a self-signed certificate for it: what adbd remembers after pairing. */
        fun generate(): Pair<PrivateKey, Certificate> {
            val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val name = X500Name("CN=Nightstrap")
            val now = System.currentTimeMillis()
            val holder = JcaX509v3CertificateBuilder(
                name, BigInteger.valueOf(now), Date(now - 86_400_000L), Date(now + 30L * 365 * 86_400_000L), name, kp.public,
            ).build(JcaContentSignerBuilder("SHA256withRSA").build(kp.private))
            return kp.private to JcaX509CertificateConverter().getCertificate(holder)
        }
    }
}

/** The shell side of the built-in connection: connect, run, stream. */
object Adb {
    private const val EXIT = "@@NSX:"

    fun supported() = Build.VERSION.SDK_INT >= 30

    fun paired(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("adbPaired", false)

    private fun setPaired(ctx: Context, v: Boolean) =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("adbPaired", v).apply()

    @Volatile private var manager: AdbManager? = null

    fun connected(): Boolean = runCatching { manager?.isConnected == true }.getOrDefault(false)

    /**
     * Connects to Wireless debugging if it was paired and is switched on (its port is found over
     * mDNS). Blocking, at most [timeoutMs].
     */
    fun connect(ctx: Context, timeoutMs: Long = 5000): Boolean {
        if (connected()) return true
        if (!supported() || !paired(ctx)) return false
        return try {
            val m = AdbManager.get(ctx)
            manager = m
            m.autoConnect(ctx.applicationContext, timeoutMs)
        } catch (_: Throwable) {
            false
        }
    }

    /** Pairs with the code shown under "Pair device with pairing code". Blocking; null when it worked. */
    fun pair(ctx: Context, port: Int, code: String): String? = try {
        val m = AdbManager.get(ctx)
        manager = m
        if (m.pair(port, code.trim())) {
            setPaired(ctx, true)
            m.autoConnect(ctx.applicationContext, 8000)
            null
        } else {
            "Android didn't accept that code."
        }
    } catch (e: Throwable) {
        e.message ?: e.javaClass.simpleName
    }

    fun forget(ctx: Context) {
        manager = null
        AdbManager.reset(ctx)
        setPaired(ctx, false)
    }

    /**
     * The command as sent: ADB's plain shell protocol has no end-of-input, so text for the
     * command's stdin travels base64-encoded in the command itself. The exit code comes back as a
     * marker line, since this protocol doesn't carry it either.
     */
    fun wrap(cmd: String, stdin: ByteArray?): String {
        val body = if (stdin != null) {
            val b64 = Base64.encodeToString(stdin, Base64.NO_WRAP)
            "echo '$b64' | base64 -d | { $cmd\n}"
        } else {
            "{ $cmd\n}"
        }
        return "$body; echo \"$EXIT$?\""
    }

    /** Output and exit code out of what came back. */
    fun unwrap(raw: String): Exec {
        val i = raw.lastIndexOf(EXIT)
        if (i < 0) return Exec(-1, raw, "")
        val code = raw.substring(i + EXIT.length).trim().takeWhile { it.isDigit() || it == '-' }.toIntOrNull() ?: -1
        return Exec(code, raw.substring(0, i), "")
    }

    fun exec(ctx: Context?, cmd: String, stdin: ByteArray? = null, timeoutSec: Long = 30): Exec {
        val m = manager
        if (m == null || !connected()) {
            if (ctx == null || !connect(ctx)) return Exec.fail("Wireless debugging isn't connected. Turn it on in Developer options, or pair again on the Setup tab.")
        }
        return try {
            val s = manager!!.openStream("shell:" + wrap(cmd, stdin))
            val out = ByteArrayOutputStream()
            val reader = thread(isDaemon = true) {
                runCatching {
                    s.openInputStream().use { input ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            synchronized(out) { out.write(buf, 0, n) }
                        }
                    }
                }
            }
            reader.join(timeoutSec * 1000)
            if (reader.isAlive) {
                runCatching { s.close() }
                return Exec(-1, synchronized(out) { out.toString() }, "Timed out after ${timeoutSec}s")
            }
            unwrap(synchronized(out) { out.toString(Charsets.UTF_8.name()) })
        } catch (e: Throwable) {
            Exec.fail("Wireless debugging: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** A long-running command (the overlay's sampler) as a [Process]. */
    fun spawn(ctx: Context, cmd: String): Process {
        check(connected() || connect(ctx)) { "Wireless debugging isn't connected" }
        return AdbProcess(manager!!.openStream("shell:$cmd"))
    }
}

/** An ADB shell stream dressed as a [Process]. Its stderr is merged into stdout by adbd. */
private class AdbProcess(private val s: AdbStream) : Process() {
    private val input = s.openInputStream()
    private val output = s.openOutputStream()

    override fun getOutputStream(): OutputStream = output
    override fun getInputStream(): InputStream = input
    override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

    override fun waitFor(): Int {
        while (!s.isClosed) Thread.sleep(100)
        return 0
    }

    override fun exitValue(): Int {
        if (!s.isClosed) throw IllegalThreadStateException("still running")
        return 0
    }

    override fun destroy() {
        runCatching { s.close() }
    }
}

/**
 * Pairing, done from the notification shade so the "Pair device with pairing code" dialog can
 * stay open: the service finds the pairing port over mDNS, then a notification asks for the code.
 */
class PairingService : Service() {
    companion object {
        const val CHANNEL = "pairing"
        private const val NOTE = 21
        const val ACTION_CODE = "app.nightstrap.pair.CODE"
        const val ACTION_STOP = "app.nightstrap.pair.STOP"
        const val KEY_CODE = "code"

        @Volatile var port = 0
            private set

        @Volatile var status: String = ""
            private set

        fun start(ctx: Context) = androidx.core.content.ContextCompat.startForegroundService(ctx, Intent(ctx, PairingService::class.java))

        /** Pairing straight from the app (split screen, or a code typed in by hand). Blocking. */
        fun pairNow(ctx: Context, portOverride: Int?, code: String): String? {
            val p = portOverride ?: port
            if (p <= 0) return "The pairing port isn't known yet. Open \"Pair device with pairing code\" first."
            return Adb.pair(ctx, p, code)
        }

        /** Opens Developer options with Wireless debugging highlighted where the phone supports it. */
        fun openDeveloperOptions(ctx: Context) {
            val i = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { ctx.startActivity(i) }.onFailure { ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    private var nsd: NsdManager? = null
    private var listener: NsdManager.DiscoveryListener? = null
    private val stopper = Runnable { stopSelf() }
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Pairing", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Asks for the Wireless debugging pairing code"
        })
        port = 0
        status = "Looking for the pairing dialog…"
        ServiceCompat.startForeground(
            this, NOTE,
            note("Pair Nightstrap", "Developer options → Wireless debugging → Pair device with pairing code", false),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        discover()
        handler.postDelayed(stopper, 5 * 60_000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_CODE -> {
                val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString()?.trim().orEmpty()
                if (code.isEmpty()) return START_NOT_STICKY
                show("Pairing…", "One moment", false)
                thread {
                    val err = Adb.pair(this, port, code)
                    if (err == null) {
                        status = "Paired"
                        getSystemService(NotificationManager::class.java).notify(NOTE + 1, done("Nightstrap is paired", "Built-in access is on. You can close Developer options."))
                        stopSelf()
                    } else {
                        status = err
                        show("That didn't work", "$err Try the code again.", true)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(stopper)
        runCatching { listener?.let { nsd?.stopServiceDiscovery(it) } }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun discover() {
        val m = getSystemService(NsdManager::class.java)
        nsd = m
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                status = "Couldn't search for the pairing port ($errorCode)"
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                m.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        if (i.port <= 0) return
                        port = i.port
                        status = "Found the pairing dialog (port ${i.port})"
                        show("Enter the pairing code", "Type the 6-digit code from the Wireless debugging dialog here.", true)
                    }
                })
            }
        }
        listener = l
        runCatching { m.discoverServices("_adb-tls-pairing._tcp", NsdManager.PROTOCOL_DNS_SD, l) }
    }

    private fun show(title: String, text: String, askCode: Boolean) =
        getSystemService(NotificationManager::class.java).notify(NOTE, note(title, text, askCode))

    private fun note(title: String, text: String, askCode: Boolean): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_key)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(!askCode)
            .addAction(0, "Cancel", PendingIntent.getService(this, 2, Intent(this, PairingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE))
        if (askCode) {
            val input = RemoteInput.Builder(KEY_CODE).setLabel("Pairing code").build()
            val pi = PendingIntent.getService(this, 1, Intent(this, PairingService::class.java).setAction(ACTION_CODE), flags)
            b.addAction(NotificationCompat.Action.Builder(0, "Enter code", pi).addRemoteInput(input).build())
            b.setPriority(NotificationCompat.PRIORITY_HIGH)
        }
        return b.build()
    }

    private fun done(title: String, text: String): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_check)
        .setContentTitle(title)
        .setContentText(text)
        .setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .build()
}
