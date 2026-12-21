package app.bottrain

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

class MainActivity : Activity() {
    private companion object {
        const val REQ_CAPTURE = 1
        const val REQ_NOTIFY = 2
    }

    private lateinit var status: TextView
    private lateinit var overlayButton: Button
    private lateinit var startButton: Button
    private lateinit var backendGroup: RadioGroup
    private var gpuCrashed = false
    private val prefs by lazy { getSharedPreferences(TrackerService.PREFS, MODE_PRIVATE) }

    private var crash: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        fun gap() = col.addView(android.view.View(this), LinearLayout.LayoutParams(MATCH_PARENT, (14 * d).toInt()))

        col.addView(TextView(this).apply {
            text = "Bot Train"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
        })
        col.addView(TextView(this).apply {
            text = "Boxes each enemy's head over the game, with an ID that follows them, and can " +
                "record the match with the boxes in."
            textSize = 15f
        })
        gap()
        status = TextView(this).apply {
            textSize = 15f
            setTextIsSelectable(true)  // a crash report can be copied
        }
        col.addView(status)
        gap()

        overlayButton = Button(this).apply {
            text = "1. Allow drawing over other apps"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
        col.addView(overlayButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        col.addView(CheckBox(this).apply {
            text = "Record a video with the boxes (saved to Movies/Bot Train)"
            isChecked = prefs.getBoolean("record", false)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("record", on).apply() }
        })
        col.addView(CheckBox(this).apply {
            text = "Also box bodies (green)"
            isChecked = prefs.getBoolean("bodies", false)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("bodies", on).apply() }
        })
        col.addView(CheckBox(this).apply {
            text = "Zoom in for far-away enemies (every 3rd frame looks at the middle of the screen up close)"
            isChecked = prefs.getBoolean("zoom", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("zoom", on).apply() }
        })
        col.addView(TextView(this).apply {
            textSize = 14f
            text = "Run the AI on (full precision on all three; the status line shows which one ran):"
        })
        val backends = listOf(
            "gpu" to "GPU (fastest on most phones)",
            "nnapi" to "AI chip (NNAPI; depends on the phone's driver)",
            "cpu" to "CPU",
        )
        val chosen = prefs.getString("backend", "gpu")
        backendGroup = RadioGroup(this)
        col.addView(backendGroup.apply {
            orientation = RadioGroup.VERTICAL
            for ((key, label) in backends) {
                addView(RadioButton(this@MainActivity).apply {
                    id = View.generateViewId()
                    text = label
                    tag = key
                })
            }
            for (i in 0 until childCount) {
                val b = getChildAt(i) as RadioButton
                if (b.tag == chosen) check(b.id)
            }
            setOnCheckedChangeListener { group, id ->
                val key = group.findViewById<RadioButton>(id)?.tag as? String ?: return@setOnCheckedChangeListener
                prefs.edit().putString("backend", key).apply()
            }
        })

        col.addView(TextView(this).apply {
            textSize = 14f
            text = "AI model:"
        })
        val models = listOf(
            "fast" to "Fast: smaller AI, more frames a second",
            "accurate" to "Accurate: bigger AI, finds about a quarter more enemies with fewer false boxes, about 3x the work per frame",
        )
        val chosenModel = prefs.getString("model", "fast")
        col.addView(RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            for ((key, label) in models) {
                val b = RadioButton(this@MainActivity).apply {
                    id = View.generateViewId()
                    text = label
                    tag = key
                }
                addView(b)
                if (key == chosenModel) check(b.id)
            }
            setOnCheckedChangeListener { group, id ->
                val key = group.findViewById<RadioButton>(id)?.tag as? String ?: return@setOnCheckedChangeListener
                prefs.edit().putString("model", key).apply()
            }
        })

        val confLabel = TextView(this).apply { textSize = 14f }
        fun setConfLabel(v: Int) {
            confLabel.text = "How sure before drawing a box: $v%  (lower finds more, but more false boxes)"
        }
        val conf = prefs.getInt("conf", 30)
        setConfLabel(conf)
        col.addView(confLabel)
        col.addView(SeekBar(this).apply {
            min = 15
            max = 80
            progress = conf
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, fromUser: Boolean) {
                    setConfLabel(v)
                    prefs.edit().putInt("conf", v).apply()
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        gap()

        startButton = Button(this).apply {
            setOnClickListener { if (TrackerService.running) stopTracker() else startTracker() }
        }
        col.addView(startButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        gap()

        col.addView(TextView(this).apply {
            textSize = 13f
            gravity = Gravity.START
            text = "When Android asks what to share, pick \"Entire screen\" so the boxes line up " +
                "with the game.\n\nSettings apply the next time you start. Stop from here or from " +
                "the notification; a recording is saved when you stop."
        })

        setContentView(ScrollView(this).apply { addView(col) })

        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        // The service marks the GPU's start and unmarks it once the GPU runs or has given up. A
        // mark left behind means the GPU took the whole app down while starting: pick the CPU.
        if (!TrackerService.running && prefs.getBoolean(TrackerService.GPU_STARTING, false)) {
            prefs.edit().putBoolean(TrackerService.GPU_STARTING, false).putString("backend", "cpu").apply()
            for (i in 0 until backendGroup.childCount) {
                val b = backendGroup.getChildAt(i) as RadioButton
                if (b.tag == "cpu") backendGroup.check(b.id)
            }
            gpuCrashed = true
        }
        if (!TrackerService.running) CrashLog.takeNew(this)?.let { crash = it }
        val canDraw = Settings.canDrawOverlays(this)
        overlayButton.isEnabled = !canDraw
        overlayButton.text = if (canDraw) "1. Drawing over other apps: allowed" else "1. Allow drawing over other apps"
        startButton.text = if (TrackerService.running) "Stop tracker" else "2. Start tracker"
        status.text = when {
            TrackerService.running -> "Running. Switch to bot play."
            !canDraw -> "Step 1 first: let Bot Train draw over other apps."
            gpuCrashed -> "The GPU stopped the app while it was starting last time, so the CPU is " +
                "picked now. You can pick the GPU again to retry."
            else -> "Ready."
        } + (crash?.let { "\n\n$it\n\n(Screenshot this and send it to fix it.)" } ?: "")
    }

    private fun startTracker() {
        if (!Settings.canDrawOverlays(this)) {
            refresh()
            return
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    private fun stopTracker() {
        startService(Intent(this, TrackerService::class.java).setAction(TrackerService.ACTION_STOP))
        startButton.postDelayed({ refresh() }, 300)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            status.text = "Screen capture wasn't allowed."
            return
        }
        startForegroundService(
            Intent(this, TrackerService::class.java)
                .putExtra(TrackerService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(TrackerService.EXTRA_RESULT_DATA, data)
        )
        startButton.postDelayed({ refresh() }, 500)
        // Get out of the way so the game can be opened.
        moveTaskToBack(true)
    }
}
