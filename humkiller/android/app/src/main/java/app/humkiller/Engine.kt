package app.humkiller

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.concurrent.thread

class AudioDev(val id: Int, val label: String, val type: Int)

/**
 * App state that outlives the activity (rotation, the screen going off): what's selected, what's
 * playing, and the latest readings from the engine. Every setter forwards straight to Native.
 */
object Engine {
    const val H = 8   // HK_MAX_HARMONICS
    private const val HF = 8   // floats per harmonic from Native.harmonics

    class Tone(var enabled: Boolean, var levelDb: Float, var phaseDeg: Float)

    class Status {
        var mode = Native.MODE_LOCK
        var armed = false
        var inputActive = false
        var freq = 60.0
        var locked = false
        var ancState = Native.ANC_IDLE
        var ancError = 0
        var findState = 0
        var rmsDb = -180.0
        /** Output + input delay the tones are played ahead by, ms (0 = not measured yet). */
        var latencyMs = 0.0
        /** Auto ANC's own measurement, from a weight change to the mic hearing it, ms (< 0 = not yet). */
        var loopDelayMs = -1.0
        /** Something is playing. Off while there's no hum to cancel. */
        var tonesOn = false
        /** The mic hears the hum (false = it stopped). */
        var humPresent = false
    }

    class ToneStatus {
        var micDb = -180f
        var snrDb = 0f
        var reductionDb = 0f
        var outDb = -180f
        var outPhase = 0f
        var ancActive = false
        /** Auto ANC: the hum stopped at this tone; it's off until it's back. */
        var held = false
        /** Auto ANC: couldn't cancel it even after re-measuring, so it's left off. */
        var muted = false
    }

    var mode = Native.MODE_LOCK; private set
    /** Start was pressed. The engine itself may still be waiting for the hum finder (see coreArmed). */
    var armed = false; private set
    /** Automatic: finds the hum by itself, picks the mode from the mic, and keeps going. */
    var auto = true; private set
    private var coreArmed = false
    private var humFound = false       // the finder found the hum this session
    private var autoFinding = false    // the running find was started by Automatic, not by you
    private var findAfter = 0L         // Automatic doesn't look again before this (elapsedRealtime)
    private var humGoneSince = 0L
    private var rejectedMic = -1       // Automatic tried this mic for Auto ANC and it couldn't hear the headphones
    /** What Automatic is doing right now, for the status line (null = nothing special). */
    var autoNote: String? = null; private set
    /** Something Automatic decided that you should know about, shown with the device warnings. */
    var autoWarning: String? = null; private set
    var fundamental = 60.0; private set
    val tones = Array(H) { Tone(it == 0, -50f, 0f) }
    var master = 1f; private set

    var outputs: List<AudioDev> = emptyList(); private set
    var inputs: List<AudioDev> = emptyList(); private set
    var outId = 0; private set
    var inId = 0; private set
    var micGranted = false
    var openResult = CLOSED; private set
    val isOpen get() = openResult >= 0

    val status = Status()
    val toneStatus = Array(H) { ToneStatus() }
    var finding = false; private set
    var findMessage: String? = null; private set

    /** The activity is on screen. When it isn't and nothing is playing, the audio is closed. */
    var uiVisible = false

    private var started = false
    private lateinit var appCtx: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var am: AudioManager
    private val main = Handler(Looper.getMainLooper())
    private val sBuf = DoubleArray(14)
    private val latBuf = DoubleArray(4)
    /** Output and input delay as measured from AAudio's timestamps, ms (0 = not yet). */
    var outLatencyMs = 0.0; private set
    var inLatencyMs = 0.0; private set
    /** The activity sets this to hear about plugged / unplugged / connected devices. */
    var onDevicesChanged: (() -> Unit)? = null
    private val hBuf = FloatArray(H * HF)
    private var silentSince = 0L
    var micSilent = false; private set

    const val CLOSED = -100

    private val OUT_TYPES = setOf(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_HEARING_AID,
    )
    private val IN_TYPES = setOf(
        AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
    )
    private val WIRED_OUT = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY,
    )
    // Bluetooth headphones playing music (not call mode, which is mono and runs the headset's own noise suppressor).
    private val BT_OUT = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
    )
    private val HEADPHONES_OUT = WIRED_OUT + BT_OUT

    fun isBluetooth(type: Int) = type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
        type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
        type == AudioDeviceInfo.TYPE_HEARING_AID

    fun isWired(type: Int) = type in WIRED_OUT

    /** A mic that can sit in an earcup: wired or USB, not the phone's own and not a Bluetooth call mic. */
    fun isExternalMic(type: Int) = type != 0 && type != AudioDeviceInfo.TYPE_BUILTIN_MIC && !isBluetooth(type)

    /** Automatic's pick: Auto ANC with a mic that can go in the earcup, Lock with the phone's mic. */
    fun autoModeFor(inp: AudioDev?) = if (inp != null && isExternalMic(inp.type)) Native.MODE_ANC else Native.MODE_LOCK

    /** Where the tones are going right now, as Android routed them (Automatic included). */
    fun routedOutput(): AudioDev? {
        val id = Native.outputDeviceId()
        return outputs.firstOrNull { it.id == id && it.id != 0 } ?: output()?.takeIf { it.id != 0 }
    }

    fun headphonesPresent() = outputs.any { it.type in HEADPHONES_OUT }

    private val deviceCb = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = changed()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = changed()
        private fun changed() {
            devicesChanged()
            onDevicesChanged?.invoke()
        }
    }

    // While cancelling, twice a second, screen on or off: reopen lost streams (a Bluetooth codec
    // change, the headset dropping out), pick up the hum finder's result, and let Automatic act.
    private val tick = object : Runnable {
        override fun run() {
            if (!uiVisible) poll()   // on screen, the activity polls faster
            if (auto && armed) autoStep()
            if (armed) main.postDelayed(this, 500)
        }
    }

    fun start(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        appCtx = app
        prefs = app.getSharedPreferences("humkiller", Context.MODE_PRIVATE)
        am = app.getSystemService(AudioManager::class.java)
        Native.init()
        check(Native.maxHarmonics() == H) { "engine has ${Native.maxHarmonics()} harmonics, UI expects $H" }
        load()
        Native.setMode(mode)
        Native.setFundamental(fundamental)
        Native.setMaster(master)
        pushTones()
        refreshDevices()
        applyAutoMode()
        // Registered for the life of the process, not the activity: a headset that drops out while
        // the screen is off still has to stop the tones.
        am.registerAudioDeviceCallback(deviceCb, main)
    }

    // ---- devices

    private fun describe(d: AudioDeviceInfo, all: List<AudioDeviceInfo>): String {
        val name = d.productName?.toString().orEmpty()
        return when (d.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> {
                val many = all.count { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC } > 1
                if (many && d.address.isNotEmpty()) "Phone mic (${d.address})" else "Phone mic"
            }
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headphones"
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY ->
                "USB-C: " + name.ifEmpty { "adapter" }
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth call mic: $name"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth: $name"
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth LE: $name"
            AudioDeviceInfo.TYPE_HEARING_AID -> "Hearing aid: $name"
            else -> name
        }
    }

    /** Re-reads the device lists. Returns true if a selection had to change. */
    fun refreshDevices(): Boolean {
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in OUT_TYPES }
        val ins = am.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.type in IN_TYPES }
        outputs = listOf(AudioDev(0, "Automatic", 0)) + outs.map { AudioDev(it.id, describe(it, outs), it.type) }
        inputs = ins.map { AudioDev(it.id, describe(it, ins), it.type) }.ifEmpty { listOf(AudioDev(0, "Automatic", 0)) }

        var changed = false
        if (outputs.none { it.id == outId }) {
            // Headphones on a USB-C adapter (or the jack) if they're there: the cable has a few ms of
            // steady delay. Else Bluetooth headphones. Else let Android route.
            outId = outputs.firstOrNull { it.type in WIRED_OUT }?.id
                ?: outputs.firstOrNull { it.type in BT_OUT }?.id
                ?: 0
            changed = true
        }
        if (inputs.none { it.id == inId }) {
            // The phone's own mic by default: Lock wants to hear the room, not a headset mic.
            inId = (inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC } ?: inputs.first()).id
            changed = true
        }
        // Automatic: a mic plugged in is one to put in the earcup, for Auto ANC.
        if (auto && input()?.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
            val ext = inputs.firstOrNull { isExternalMic(it.type) && it.id != rejectedMic }
            if (ext != null) {
                inId = ext.id
                changed = true
            }
        }
        return changed
    }

    /** Something was plugged in or out, connected or dropped, or a stream lost its device. */
    fun devicesChanged(reopen: Boolean = false) {
        val before = outId
        val hadPhones = headphonesPresent()
        val changed = refreshDevices()
        // Headphones unplugged or the headset gone mid-cancel: stop, rather than move the tones to
        // the phone speaker.
        if (armed && (outId != before || (hadPhones && !headphonesPresent()))) setArmed(false)
        applyAutoMode()
        if ((changed || reopen) && isOpen) open()
    }

    fun output() = outputs.firstOrNull { it.id == outId }
    fun input() = inputs.firstOrNull { it.id == inId }

    fun selectOutput(id: Int) {
        if (id == outId) return
        outId = id
        if (isOpen) open()
    }

    fun selectInput(id: Int) {
        if (id == inId) return
        inId = id
        autoWarning = null
        if (id == rejectedMic) rejectedMic = -1   // picked again by hand: try it
        applyAutoMode()
        if (isOpen) open()
    }

    fun open() {
        openResult = Native.open(outId, inId, micGranted)
    }

    fun close() {
        Native.close()
        openResult = CLOSED
    }

    // ---- settings

    fun setMode(m: Int) {
        if (m == mode) return
        mode = m
        Native.setMode(m)
        save()
    }

    fun setAuto(a: Boolean) {
        if (a == auto) return
        auto = a
        autoNote = null
        autoWarning = null
        if (a) {
            rejectedMic = -1
            if (refreshDevices() && isOpen) open()
            applyAutoMode()
        } else if (armed && !coreArmed) {
            armCore(true)   // it was waiting for the finder: start with what's set
        }
        save()
    }

    private fun applyAutoMode() {
        if (auto) setMode(autoModeFor(input()))
    }

    private fun armCore(a: Boolean) {
        coreArmed = a
        Native.setArmed(a)
    }

    fun setArmed(a: Boolean) {
        if (a == armed) return
        armed = a
        val svc = Intent(appCtx, HumService::class.java)
        // The foreground service is what lets the mic keep listening with the screen off.
        if (a) {
            appCtx.startForegroundService(svc)
            main.removeCallbacks(tick)
            main.postDelayed(tick, 500)
            if (auto && !humFound) {
                // Find the hum first, then start: no measuring tones at a frequency that isn't there.
                armCore(false)
                startFind(byAuto = true)
            } else {
                armCore(true)
            }
        } else {
            armCore(false)
            autoNote = null
            humGoneSince = 0L
            appCtx.stopService(svc)
            if (!uiVisible) close()   // stopped from the notification: let go of the mic too
        }
    }

    fun setFundamental(hz: Double) {
        val f = (hz.coerceIn(20.0, 2000.0) * 1000).let { Math.round(it) / 1000.0 }
        if (f == fundamental) return
        fundamental = f
        Native.setFundamental(f)
        save()
    }

    fun nudge(d: Double) = setFundamental(fundamental + d)

    fun setTone(k: Int, enabled: Boolean = tones[k].enabled, levelDb: Float = tones[k].levelDb, phaseDeg: Float = tones[k].phaseDeg) {
        var p = phaseDeg
        while (p > 180f) p -= 360f
        while (p < -180f) p += 360f
        tones[k].enabled = enabled
        tones[k].levelDb = levelDb.coerceIn(-80f, -20f)
        tones[k].phaseDeg = p
        Native.setHarmonic(k, enabled, tones[k].levelDb, p)
        save()
    }

    fun setMaster(g: Float) {
        master = g.coerceIn(0f, 1f)
        Native.setMaster(master)
        save()
    }

    fun ancRestart() = Native.ancRestart()

    private fun pushTones() = tones.forEachIndexed { k, t -> Native.setHarmonic(k, t.enabled, t.levelDb, t.phaseDeg) }

    // ---- hum finder

    fun findHum() = startFind(byAuto = false)

    private fun startFind(byAuto: Boolean) {
        if (!status.inputActive && !(isOpen && micGranted)) {
            if (!byAuto) findMessage = "Needs the mic."
            return
        }
        finding = true
        autoFinding = byAuto
        if (byAuto) autoNote = "Finding the hum…" else findMessage = "Listening for about a second…"
        Native.findStart()
    }

    private fun computeFind() = thread(name = "hum-finder") {
        val r = DoubleArray(2 + H)
        Native.findCompute(r)
        main.post { applyFind(r) }
    }

    private fun applyFind(r: DoubleArray) {
        val byAuto = autoFinding
        autoFinding = false
        findAfter = SystemClock.elapsedRealtime() + 15_000
        if (r[0] == 0.0) {
            if (!byAuto) {
                findMessage = "No steady hum found. Get the phone closer to it, or type the frequency in."
                return
            }
            // Lock can start anyway: it plays nothing until a hum turns up. Auto ANC would only fail.
            autoNote = "No steady hum yet. Listening, and looking again every 15 s."
            if (armed && !coreArmed && mode == Native.MODE_LOCK) armCore(true)
            return
        }
        val f0 = r[1]
        val on = (0 until H).map { r[2 + it] >= 10.0 }.toMutableList()
        if (on.none { it }) on[0] = true
        val list = (0 until H).filter { on[it] }.joinToString(", ") { "%.0f Hz".format(f0 * (it + 1)) }
        // Automatic leaves a hum it's already on alone: retuning would start the cancelling over.
        val same = Math.abs(f0 - fundamental) < 0.3 && (0 until H).all { tones[it].enabled == on[it] }
        if (!byAuto || !same) {
            setFundamental(f0)
            for (k in 0 until H) setTone(k, enabled = on[k])
        }
        humFound = true
        val msg = "Found %.3f Hz. Tones on: %s".format(f0, list)
        if (byAuto) autoNote = null
        findMessage = msg
        if (armed && !coreArmed) armCore(true)
        else if (byAuto && same && mode == Native.MODE_ANC && status.ancState == Native.ANC_FAILED) ancRestart()
    }

    // ---- Automatic (twice a second while cancelling)

    private fun autoStep() {
        if (finding || !status.inputActive) return
        val now = SystemClock.elapsedRealtime()
        if (!humFound || !coreArmed) {
            if (now >= findAfter) startFind(byAuto = true)
            return
        }
        // Auto ANC on a mic that can't hear the headphones or sends nothing (often a USB-C adapter
        // with no mic actually plugged in): go back to Lock with the phone's own mic.
        val ancBroken = mode == Native.MODE_ANC &&
            ((status.ancState == Native.ANC_FAILED && status.ancError == Native.ANC_ERR_NO_PATH) || micSilent)
        if (ancBroken) {
            rejectedMic = inId
            val phoneMic = inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            if (phoneMic != null) {
                selectInput(phoneMic.id)
                autoWarning = "That mic couldn't hear the headphones, so Automatic is using Lock with the phone's mic. " +
                    "For Auto ANC, tuck the mic inside an earcup and pick it again."
            }
            return
        }
        // The hum's been gone a while (or moved where the PLL can't follow): look again now and then.
        // When the same hum comes back, cancelling picks it up by itself without this.
        val gone = !status.humPresent || (mode == Native.MODE_ANC && status.ancState == Native.ANC_FAILED)
        if (!gone) {
            humGoneSince = 0L
            autoNote = null
            return
        }
        if (humGoneSince == 0L) humGoneSince = now
        if (now - humGoneSince > 8_000) {
            autoNote = "The hum stopped. Tones off; listening for it, or for a new one."
            if (now >= findAfter) startFind(byAuto = true)
        }
    }

    // ---- polling (the activity calls this ~15 times a second)

    fun poll() {
        if (Native.needsReopen() && isOpen) devicesChanged(reopen = true)
        Native.status(sBuf)
        status.mode = sBuf[0].toInt()
        status.armed = sBuf[1] != 0.0
        status.inputActive = sBuf[2] != 0.0
        status.freq = sBuf[3]
        status.locked = sBuf[4] != 0.0
        status.ancState = sBuf[5].toInt()
        status.ancError = sBuf[6].toInt()
        status.findState = sBuf[7].toInt()
        status.rmsDb = sBuf[8]
        status.latencyMs = sBuf[10]
        status.loopDelayMs = sBuf[11]
        status.tonesOn = sBuf[12] != 0.0
        status.humPresent = sBuf[13] != 0.0
        Native.latency(latBuf)
        outLatencyMs = latBuf[0]
        inLatencyMs = latBuf[1]
        Native.harmonics(hBuf)
        for (k in 0 until H) {
            val t = toneStatus[k]
            val o = k * HF
            t.micDb = hBuf[o]
            t.snrDb = hBuf[o + 1]
            t.reductionDb = hBuf[o + 2]
            t.outDb = hBuf[o + 3]
            t.outPhase = hBuf[o + 4]
            t.ancActive = hBuf[o + 5] != 0f
            t.held = hBuf[o + 6] != 0f
            t.muted = hBuf[o + 7] != 0f
        }
        if (finding && status.findState == Native.FIND_READY) {
            finding = false
            computeFind()
        }
        val now = System.currentTimeMillis()
        if (status.inputActive && status.rmsDb < -150) {
            if (silentSince == 0L) silentSince = now
            micSilent = now - silentSince > 2000
        } else {
            silentSince = 0L
            micSilent = false
        }
    }

    // ---- saved between launches (not the phase: that only means something within one session)

    private fun load() {
        mode = prefs.getInt("mode", Native.MODE_LOCK)
        auto = prefs.getBoolean("auto", true)
        fundamental = Math.round(prefs.getFloat("f0", 60f) * 1000.0) / 1000.0
        master = prefs.getFloat("master", 1f)
        for (k in 0 until H) {
            tones[k].enabled = prefs.getBoolean("en$k", k == 0)
            tones[k].levelDb = prefs.getFloat("lvl$k", -50f)
        }
    }

    private fun save() {
        val e = prefs.edit()
        e.putInt("mode", mode).putBoolean("auto", auto).putFloat("f0", fundamental.toFloat()).putFloat("master", master)
        for (k in 0 until H) e.putBoolean("en$k", tones[k].enabled).putFloat("lvl$k", tones[k].levelDb)
        e.apply()
    }
}
