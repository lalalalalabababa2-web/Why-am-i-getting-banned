package app.offlineai.chat.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.net.Uri
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import app.offlineai.chat.App
import app.offlineai.chat.ChatController
import app.offlineai.chat.R
import app.offlineai.chat.data.Attachment
import app.offlineai.chat.data.Catalog
import app.offlineai.chat.data.Device
import app.offlineai.chat.data.FileImport
import app.offlineai.chat.data.MediaImport
import app.offlineai.chat.data.PictureDetail
import app.offlineai.chat.data.ModelStore
import app.offlineai.chat.data.Settings
import app.offlineai.chat.data.SoundRecorder
import app.offlineai.chat.engine.EngineController
import app.offlineai.chat.pool.LendService
import java.util.Locale
import java.util.concurrent.Executors
import app.offlineai.chat.engine.Runtime as EngineRuntime

class MainActivity : AppCompatActivity(), ChatController.Listener, EngineController.StateListener {
    private lateinit var app: App
    private lateinit var list: RecyclerView
    private lateinit var lm: ChatLayoutManager
    private lateinit var scroller: ChatScroller
    private lateinit var adapter: MessageAdapter
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var input: EditText
    private var composerWasBlank = true
    private lateinit var send: ImageButton
    private lateinit var jump: ImageButton
    private lateinit var progress: ProgressBar
    private lateinit var empty: LinearLayout
    /** What scrolls [empty]; shown and hidden with it (hidden, it must not take the chat's touches). */
    private lateinit var emptyScroll: android.widget.ScrollView
    private lateinit var emptyText: TextView
    private lateinit var emptyButton: TextView
    private lateinit var emptyMore: TextView
    /** The empty screen's suggestions and buttons: hidden while the keyboard is up. */
    private lateinit var emptyExtras: LinearLayout
    /** What the empty screen's main button does right now. */
    private var emptyAction: () -> Unit = {}
    /** A first model downloading from the empty screen: it loads the moment it is on the phone. */
    private var firstPending: String? = null
    private lateinit var starters: LinearLayout
    private lateinit var talk: View
    private lateinit var emptyTitle: TextView
    /** The chat the starter cards were picked for: a new chat gets a new few. */
    private var startersFor: String? = null
    private lateinit var voiceBar: LinearLayout
    private lateinit var voiceState: TextView
    private lateinit var attach: ImageButton
    /** Web search: Off, Auto (questions that need facts) or Always; tap to change. */
    private lateinit var webButton: TextView
    /** Thinking on or off for the next replies (lit when on), for models that can think. */
    private lateinit var thinkButton: TextView
    private lateinit var draftScroll: HorizontalScrollView
    private lateinit var draftRow: LinearLayout

    /** Attachments still being copied in (a video's frames take a moment). */
    private var preparing = 0
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "attach") }

    private val pickPictures = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris ->
        if (uris.isNotEmpty()) importMedia("image", uris)
    }
    private val pickVideo = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) importMedia("video", listOf(uri))
    }
    private val pickSound = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importMedia("audio", listOf(uri))
    }
    /** A photo taken now with the phone's camera app, saved where this app can read it. */
    private var cameraFile: java.io.File? = null
    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = cameraFile
        cameraFile = null
        if (ok && f != null && f.length() > 0) importMedia("image", listOf(Uri.fromFile(f)))
        else f?.delete()
    }
    /** Any files: APK, ZIP, PDF, code, documents… (read here on the phone, see FileImport). */
    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importMedia("file", uris.take(6))
    }
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) record() else toast("Recording needs the microphone permission.")
    }
    private val askMicToDictate = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val toTalk = talkAfterPermission
        talkAfterPermission = false
        when {
            !ok -> toast("Speaking a message needs the microphone permission.")
            toTalk -> voice.start()
            else -> startDictation()
        }
    }
    /** The microphone permission was asked for to start talking, not for one message. */
    private var talkAfterPermission = false

    /** Talking: listen, send what was said, read the reply aloud, listen again. */
    private val voice: VoiceLoop = VoiceLoop(object : VoiceLoop.Hooks {
        override fun listen(): Boolean {
            // a moment first, so the last recognizer has let go of the microphone and the reply's
            // voice has died down; what goes wrong after that ends the conversation
            send.postDelayed({
                if (voice.state == VoiceLoop.State.LISTENING && dictation == null && !startDictation()) voice.failed()
            }, 300)
            return true
        }
        override fun send(words: String): Boolean = sendNow(words)
        override fun speak(text: String): Boolean {
            val id = voiceReplyId ?: return false
            ReadAloud.read(this@MainActivity, id, text) { voice.spoken() }
            return true
        }
        override fun quiet() {
            cancelDictation()
            ReadAloud.stop()
        }
        override fun changed() = refreshVoice()
    })
    /** The reply being read aloud while talking. */
    private var voiceReplyId: String? = null
    /** The reply was stopped by hand while talking: listen again instead of reading it out. */
    private var voiceStopped = false
    /** Whether the send button shows the microphone (a long press starts talking). */
    private var micShown = false
    /** Talking was asked for (the app's shortcut) while the model was still loading: it starts once it has. */
    private var talkWhenLoaded = false

    /** Speech turned into text in the message box, while listening; null otherwise. */
    private var dictation: Dictation? = null
    /** What the box held when listening started; the spoken words go after it. */
    private var dictationBefore = ""
    /** Whether this phone turns speech into text offline (then an empty box offers a microphone). */
    private val canDictate by lazy { Dictation.available(this) }
    /** The send button's colour as last set (accent, or the listening colour). */
    private var sendListening: Boolean? = null
    /** The icon the send button shows; a change makes it pop. */
    private var sendIcon = 0

    /** Theme, accent and text size this screen was built with; a change rebuilds it. */
    private var look = ""
    private var renderPending = false
    private val renderReply = Runnable {
        renderPending = false
        adapter.replyChanged()
    }

    private fun lookOf() = "${app.settings.theme}|${app.settings.accent}|${app.settings.fontScale}|${Palette.dark}"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(STATE_CAMERA)?.let { cameraFile = java.io.File(it) }
        app = App.of(this)
        Palette.apply(this, app.settings)
        look = lookOf()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.bg)
        }

        // top bar: chats · model (tap to change) · new chat · settings
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        bar.addView(iconButton(R.drawable.ic_chats, "Chats") {
            startActivity(Intent(this, ChatsActivity::class.java))
        })
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = ripple(null, dp(10).toFloat())
            setOnClickListener { v -> switchModel(v) }
        }
        title = text("Nyx", 16f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        subtitle = text("", 12f, Palette.text3).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        titleBox.addView(title)
        titleBox.addView(subtitle)
        bar.addView(titleBox, lp(0, WRAP, 1f))
        bar.addView(iconButton(R.drawable.ic_add, "New chat") {
            app.chat.newChat()
            input.setText("")
        }.apply {
            // held: a new chat with a character
            setOnLongClickListener {
                CharactersSheet.show(this@MainActivity, app) { input.setText("") }
                true
            }
        })
        bar.addView(iconButton(R.drawable.ic_settings, "Settings") {
            startActivity(Intent(this, SettingsActivity::class.java))
        })
        root.addView(bar, lp(MATCH, WRAP))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(Palette.accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Palette.surface2)
            visibility = View.INVISIBLE
        }
        root.addView(progress, lp(MATCH, dp(3)))

        val middle = FrameLayout(this)
        adapter = MessageAdapter(app, object : MessageAdapter.Actions {
            override fun editLast(text: String) {
                input.setText(text)
                input.setSelection(text.length)
                input.requestFocus()
                // its pictures, video or sound came back into the composer too: show them there,
                // or they went out again with the message without being seen or removable
                refreshDraft()
                updateSend()
            }

            override fun selectText(text: String) = SelectTextActivity.open(this@MainActivity, text)
            override fun keepInPlace(anchor: View, change: () -> Unit) = scroller.keepInPlace(anchor, change)
            override fun isFollowing() = scroller.following
        })
        adapter.options = renderOptions()
        lm = ChatLayoutManager(this)
        list = RecyclerView(this).apply {
            layoutManager = lm
            adapter = this@MainActivity.adapter
            itemAnimator = null
            clipToPadding = false
            setPadding(0, 0, 0, dp(16))
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setItemViewCacheSize(6)
        }
        middle.addView(list, FrameLayout.LayoutParams(MATCH, MATCH))
        scroller = ChatScroller(list, lm, enabled = { app.settings.autoFollow }, onChange = { updateJump() })

        jump = ImageButton(this).apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_arrow_down)?.mutate()?.apply { setTint(Palette.text) })
            background = ripple(rounded(Palette.surface3, dp(20).toFloat(), dp(1), Palette.borderStrong), dp(20).toFloat())
            contentDescription = "Jump to the newest text"
            elevation = dp(2).toFloat()
            isFocusable = false
            visibility = View.GONE
            setOnClickListener { scroller.jumpToBottom(smooth = true) }
        }
        middle.addView(jump, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(12)
        })

        empty = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(16), dp(32), dp(48))
        }
        empty.addView(Moon(this), lp(dp(56), dp(56)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        emptyTitle = text("Nyx", 28f, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
        }
        empty.addView(emptyTitle, lp(MATCH, WRAP))
        emptyText = text("", 15f, Palette.text2).apply { gravity = Gravity.CENTER }
        empty.addView(emptyText, lp(MATCH, WRAP))
        emptyAction = { startActivity(Intent(this, ModelsActivity::class.java)) }
        emptyButton = pill("Choose a model", primary = true) { emptyAction() }
        empty.addView(emptyButton, lp(WRAP, WRAP).apply { topMargin = dp(20); gravity = Gravity.CENTER_HORIZONTAL })
        emptyMore = pill("See all models") { startActivity(Intent(this, ModelsActivity::class.java)) }.apply { visibility = View.GONE }
        empty.addView(emptyMore, lp(WRAP, WRAP).apply { topMargin = dp(10); gravity = Gravity.CENTER_HORIZONTAL })
        // the rest goes while the keyboard is up: there is no room for it above the message box then
        emptyExtras = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        empty.addView(emptyExtras, lp(MATCH, WRAP))
        // a few things to try, as cards two by two; a tap puts the words in the message box (not sent) to change first
        starters = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        emptyExtras.addView(starters, lp(MATCH, WRAP).apply { topMargin = dp(24) })
        fillStarters()
        // the other ways to start, as round buttons side by side
        val quick = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        talk = quickAction(R.drawable.ic_mic, "Talk", "Talk instead of typing") { startTalk() }.apply { visibility = View.GONE }
        quick.addView(talk, lp(0, WRAP, 1f))
        quick.addView(quickAction(R.drawable.ic_person, "Character", "Chat with a character") {
            CharactersSheet.show(this, app) { input.setText("") }
        }, lp(0, WRAP, 1f))
        quick.addView(quickAction(R.drawable.ic_image, "Picture", "Make a picture") { openPictures() }, lp(0, WRAP, 1f))
        quick.addView(quickAction(R.drawable.ic_translate, "Tools", "Translate, humanize, fix text") {
            startActivity(Intent(this, ToolsActivity::class.java))
        }, lp(0, WRAP, 1f))
        emptyExtras.addView(quick, lp(MATCH, WRAP).apply { topMargin = dp(20) })
        emptyExtras.addView(text("About & credits", 13f, Palette.text3).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = ripple(null, dp(14).toFloat())
            setOnClickListener { startActivity(Intent(this@MainActivity, AboutActivity::class.java)) }
        }, lp(WRAP, WRAP).apply { topMargin = dp(18); gravity = Gravity.CENTER_HORIZONTAL })
        // scrolls when it is taller than the screen (big fonts), centred when it is not
        emptyScroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(empty, FrameLayout.LayoutParams(MATCH, WRAP))
        }
        middle.addView(emptyScroll, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(middle, lp(MATCH, 0, 1f))

        // The message box floats over the end of the chat: the conversation scrolls on under it and
        // fades out above it, instead of stopping at a hard edge.
        val dock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // the chat fades out behind the box: no words in the gap under it, over the keyboard
        val fade = View(this).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(androidx.core.graphics.ColorUtils.setAlphaComponent(Palette.bg, 0), Palette.bg, Palette.bg),
            )
            isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        middle.addView(fade, FrameLayout.LayoutParams(MATCH, dp(40), Gravity.BOTTOM))
        middle.addView(dock, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        val glass = { a: Int -> androidx.core.graphics.ColorUtils.setAlphaComponent(Palette.bg, a) }

        // attachments waiting to go with the next message
        draftRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(6), dp(12), 0)
        }
        draftScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(draftRow)
        }
        draftScroll.background = rounded(glass(0xE6), dp(18).toFloat())
        dock.addView(draftScroll, lp(MATCH, WRAP).apply { setMargins(dp(10), 0, dp(10), dp(4)) })

        // while talking: what is happening, and a way out
        voiceBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(12), dp(2))
            visibility = View.GONE
        }
        // read out by TalkBack as it changes
        voiceState = text("", 14f, Palette.text2).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        voiceBar.addView(voiceState, lp(0, WRAP, 1f))
        voiceBar.addView(pill("End") { voice.stop() }, lp(WRAP, WRAP).apply { marginStart = dp(8) })
        voiceBar.background = rounded(glass(0xE6), dp(18).toFloat())
        dock.addView(voiceBar, lp(MATCH, WRAP).apply { setMargins(dp(10), 0, dp(10), dp(4)) })

        // composer
        // the box: what you type on top, its full width; under it the paperclip, Search and Think,
        // and the send button at the end
        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(6))
            // solid: the frosted glass it had let the reply's words flicker through, sharp, while it
            // was written (and redrew the whole chat behind it on every word)
            background = rounded(Palette.surface1, dp(26).toFloat(), dp(1),
                androidx.core.graphics.ColorUtils.setAlphaComponent(Palette.borderStrong, 0x90))
        }
        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        attach = iconButton(R.drawable.ic_attach, "Attach a picture, video or sound", Palette.text2) { showAttachMenu(attach) }
        tools.addView(attach, lp(dp(40), dp(40)))
        // the chips share what the send button leaves: a large font clips them, never the button
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        webButton = chip(R.drawable.ic_globe, "Search") { cycleWebSearch() }
        // a long press: how many websites it reads
        webButton.setOnLongClickListener {
            Sheet(this, "Web search", "Tap Search to go Off, Auto (questions that need facts) or Always.")
                .view(websitesSlider(app.settings))
                .button("Done") {}
                .show()
            true
        }
        chips.addView(webButton, lp(WRAP, dp(34)).apply { marginStart = dp(2) })
        thinkButton = chip(R.drawable.ic_think, "Think") { toggleThinking() }
        chips.addView(thinkButton, lp(WRAP, dp(34)).apply { marginStart = dp(6) })
        tools.addView(chips, lp(0, WRAP, 1f))
        updateWeb()
        updateThink()
        input = EditText(this).apply {
            hint = "Message"
            setHintTextColor(Palette.text3)
            setTextColor(Palette.text)
            textSize = 15f * Palette.fontScale
            background = null
            setPadding(dp(10), dp(10), dp(10), dp(6))
            minHeight = dp(42)
            maxLines = 6
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            // with "Enter sends" the keyboard shows a send key instead (see applyEnterKey)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                    // the key only sends; stopping a reply stays the button's job
                    if (!app.chat.generating) onSendOrStop()
                    true
                } else {
                    false
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    updateSend()
                    // the first character of a message: the model starts getting ready for it
                    val blank = s.isNullOrBlank()
                    if (!blank && composerWasBlank) app.chat.readAhead()
                    composerWasBlank = blank
                }
            })
        }
        input.gravity = Gravity.TOP or Gravity.START
        // Enter in an empty box (or before the first word) only made blank lines: the box grew
        // taller, its hint went, and the button turned into a microphone over nothing to send
        input.filters = arrayOf(android.text.InputFilter { source, start, end, dest, dstart, _ ->
            val added = source.subSequence(start, end)
            if ('\n' !in added || dest.subSequence(0, dstart).isNotBlank()) null
            else added.toString().trimStart('\n', '\r', ' ', '\t')
        })
        composer.addView(input, lp(MATCH, WRAP))
        composer.addView(tools, lp(MATCH, WRAP))
        send = ImageButton(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER
            background = sendBackground(Palette.accent)
            setOnClickListener { onSendOrStop() }
            setOnLongClickListener {
                if (!micShown) return@setOnLongClickListener false
                startTalk()
                true
            }
        }
        send.pressable(0.92f)
        tools.addView(send, lp(dp(44), dp(44)))
        val capsule = FrameLayout(this).apply {
            elevation = dp(4).toFloat()
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, dp(26).toFloat())
            }
            clipToOutline = true
        }
        capsule.addView(composer, FrameLayout.LayoutParams(MATCH, WRAP))
        dock.addView(capsule, lp(MATCH, WRAP).apply { setMargins(dp(10), dp(6), dp(10), dp(10)) })
        // the end of the chat stays reachable above the box, however tall the box grows
        dock.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val h = bottom - top
            if (h == oldBottom - oldTop) return@addOnLayoutChangeListener
            val wasFollowing = scroller.following
            // after this layout pass, not during it
            list.post {
                // from the box's middle down it is solid; above that the chat fades into it
                fade.layoutParams = fade.layoutParams.apply { height = h / 2 + dp(28) }
                list.setPadding(0, 0, 0, h + dp(12))
                // the empty screen's buttons stay above the box too
                empty.setPadding(empty.paddingLeft, empty.paddingTop, empty.paddingRight, h + dp(16))
                (jump.layoutParams as FrameLayout.LayoutParams).bottomMargin = h + dp(8)
                jump.requestLayout()
                if (wasFollowing) scroller.jumpToBottom(smooth = false)
            }
        }

        setContentView(root)
        edgeToEdge(root)
        root.viewTreeObserver.addOnGlobalLayoutListener {
            val keyboard = ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            val want = if (keyboard) View.GONE else View.VISIBLE
            if (emptyExtras.visibility != want) emptyExtras.visibility = want
        }

        app.chat.addListener(this)
        app.engine.addListener(this)
        adapter.reset()
        scroller.jumpToBottom(smooth = false)

        app.nativeError?.let { showMessage("The engine did not start", it, null) }
        val crashed = app.lastExit != null
        app.lastExit?.let { exit ->
            app.lastExit = null
            showMessage(exit.title, exit.message, exit.details)
        }
        // not on top of a problem report: it shows the next time instead
        if (!crashed && app.nativeError == null) {
            WhatsNew.maybeShow(this, app.settings.whatsNewSeen) { app.settings.whatsNewSeen = it }
        }
        app.loadLastModel()
        // lending was left on: it carries on (a foreground service can only start from a screen)
        LendService.takeStopNote(this)
        if (app.settings.lending) {
            runCatching { LendService.start(this, app.settings.lendCode, app.settings.lendName) }
        }
        refreshDraft()
        refreshAll()
        if (savedInstanceState == null) handleShortcut(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShortcut(intent)
    }

    /** The app's shortcuts (long-press its icon): a new chat, or a new chat to talk in. */
    private fun handleShortcut(intent: Intent?) {
        val action = intent?.action
        if (action == ACTION_SHARED) return openShared(intent)
        if (action != ACTION_TALK && action != ACTION_NEW_CHAT) return
        app.chat.newChat()
        input.setText("")
        if (action != ACTION_TALK) return
        when {
            !canDictate -> toast("Talking needs speech recognition that works offline, which phones have from Android 12 on.")
            app.engine.loaded == null && app.engine.isLoading -> talkWhenLoaded = true
            else -> startTalk()
        }
    }

    /**
     * Something shared from another app (see ShareActivity): a new chat with the words in the
     * message box and the files attached, waiting for a question. Nothing is sent.
     */
    private fun openShared(intent: Intent) {
        val words = intent.getStringExtra(EXTRA_SHARED_TEXT).orEmpty()
        val files = intent.getStringArrayListExtra(EXTRA_SHARED_FILES).orEmpty()
        val kinds = intent.getStringArrayListExtra(EXTRA_SHARED_KINDS).orEmpty()
        // handled once: coming back to this screen later must not open it again
        setIntent(Intent(this, MainActivity::class.java))
        app.chat.newChat()
        input.setText("")
        if (words.length > SHARED_WORDS_IN_BOX) {
            // a long text goes in as a file the model reads, not into the message box
            val f = java.io.File(ShareActivity.newDir(this), "Shared text.txt")
            runCatching { f.writeText(words) }.onSuccess { importMedia("file", listOf(Uri.fromFile(f))) }
        } else if (words.isNotEmpty()) {
            input.setText(if (words.contains('\n') || words.length >= 80) "$words\n\n" else "$words ")
            input.setSelection(input.text.length)
            input.requestFocus()
        }
        files.indices.filter { it < kinds.size }
            .groupBy({ kinds[it] }, { Uri.fromFile(java.io.File(files[it])) })
            .forEach { (kind, uris) -> importMedia(kind, uris) }
        refreshAll()
    }

    // While a reply is on its way the header is redrawn every second: the time left keeps moving,
    // and a model that has run out of memory says so even in the middle of a long step.
    private val ticker = object : Runnable {
        override fun run() {
            if (app.chat.generating) refreshHeader()
            // no model yet: a download's progress, and the first model loaded the moment it is here
            if (app.engine.loaded == null && !app.engine.isLoading && app.nativeError == null) {
                refreshEmpty()
                val waiting = firstPending
                if (waiting != null && !app.models.isDownloading(waiting)) {
                    firstPending = null
                    app.models.find(waiting)?.let { app.loadModel(it) }
                }
            }
            subtitle.postDelayed(this, 1000)
        }
    }

    override fun onStart() {
        super.onStart()
        subtitle.removeCallbacks(ticker)
        subtitle.postDelayed(ticker, 1000)
    }

    override fun onStop() {
        subtitle.removeCallbacks(ticker)
        voice.stop()
        cancelDictation()
        super.onStop()
    }

    override fun onDestroy() {
        app.chat.removeListener(this)
        app.engine.removeListener(this)
        list.removeCallbacks(renderReply)
        scroller.detach()
        io.shutdown()
        super.onDestroy()
    }

    private fun toast(s: String?) = Toast.makeText(this, s ?: "Something went wrong.", Toast.LENGTH_LONG).show()

    private var lastNote: Toast? = null

    /** A short note that replaces the one before: quick taps no longer queue a line of them. */
    private fun note(s: String) {
        lastNote?.cancel()
        lastNote = Toast.makeText(this, s, Toast.LENGTH_SHORT).also { it.show() }
    }

    // ---------------------------------------------------------------- attachments

    /** The Pictures screen, with what is in the message box as the picture's description. */
    private fun openPictures() {
        val words = input.text?.toString()?.trim().orEmpty()
        startActivity(Intent(this, PicturesActivity::class.java).putExtra(PicturesActivity.EXTRA_PROMPT, words))
    }

    private fun showAttachMenu(anchor: View) {
        // picture support may have finished downloading since the model was loaded
        runCatching { app.models.poll() }
        if (app.needsReload() && !app.chat.generating) {
            app.reloadIfNeeded()
            toast("Loading the model again with its picture support. Try again in a moment.")
            return
        }
        val loaded = app.engine.loaded
        val local = loaded?.let { app.models.find(it.key) }
        // Gemini writing every reply sees pictures whatever the model on the phone can do
        val online = app.settings.geminiAlways && app.geminiReady
        if ((loaded == null || local == null) && !online) {
            toast("Load a model first.")
            return
        }
        val sees = online || loaded?.info?.vision == true
        val hears = !online && loaded?.info?.audio == true
        val sheet = Sheet(this, "Add to your message")
        if (app.settings.webSearch) {
            sheet.item("Web search is on", R.drawable.ic_globe, "Tap to turn it off: then nothing leaves the phone") { setWebSearch(false) }
        } else {
            sheet.item("Search the web", R.drawable.ic_globe, "Answers from pages found online, listed under your message") { setWebSearch(true) }
        }
        sheet.item("Make a picture", R.drawable.ic_image, "From what you have typed, here on the phone") { openPictures() }
        val mic = {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                record()
            } else {
                askMic.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        if (sees) {
            sheet.item("Photo", R.drawable.ic_image, "Up to four pictures") {
                pickPictures.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            sheet.item("Camera", R.drawable.ic_image, "Take a photo now") { openCamera() }
            sheet.item("Video", R.drawable.ic_video, "Sent as a few frames with their times") {
                pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
            }
        }
        if (hears) {
            sheet.item("Record sound", R.drawable.ic_mic) { mic() }
            sheet.item("Sound file", R.drawable.ic_audio) { pickSound.launch(arrayOf("audio/*")) }
        }
        sheet.item("File", R.drawable.ic_file, "APK, ZIP, PDF, code, Word, Excel… anything: read here on the phone") {
            pickFiles.launch(arrayOf("*/*"))
        }
        if (!sees && !hears && local != null) {
            val extra = local.catalog?.pictures
            if (extra != null && !local.hasPictures) {
                sheet.item("Add picture support", R.drawable.ic_image, "A ${ModelStore.formatBytes(extra.sizeBytes)} download for ${local.displayName}") {
                    startActivity(Intent(this, ModelsActivity::class.java))
                }
            } else if (local.catalog == null && local.file.isFile && local.file.name.endsWith(".gguf", ignoreCase = true) && !local.hasPictures) {
                // imported from the phone: its picture file (mmproj) is picked on the Models screen
                sheet.item("Add picture support", R.drawable.ic_image, "Give ${local.displayName} its mmproj file, on the Models screen") {
                    startActivity(Intent(this, ModelsActivity::class.java))
                }
            } else {
                sheet.item("${local.displayName} cannot see pictures", R.drawable.ic_image, enabled = false)
                sheet.item("Models that can", R.drawable.ic_chip) { startActivity(Intent(this, ModelsActivity::class.java)) }
            }
        }
        sheet.show()
    }

    /** Copies picked files into the chat's own storage (pictures shrunk, videos turned into frames, sound into WAV). */
    private fun importMedia(kind: String, uris: List<Uri>) {
        val chatId = app.chat.conversation.id
        val dir = app.chat.mediaDir()
        val detail = app.settings.pictureDetail
        val frames = app.settings.videoFrames
        preparing += uris.size
        refreshDraft()
        updateSend()
        val ctx = applicationContext
        io.execute {
            for (uri in uris) {
                val result = runCatching {
                    when (kind) {
                        "image" -> MediaImport.image(ctx, uri, dir, detail.maxSide, closeUps = detail == PictureDetail.FINEST)
                        "video" -> MediaImport.video(ctx, uri, dir, frames, detail.maxSide)
                        // a PDF as its words where Android reads them (15 and up), else (a scan, older Android) its pages as
                        // pictures; anything else as its readable text
                        "file" -> if (FileImport.isPdf(MediaImport.displayName(ctx, uri), ctx.contentResolver.getType(uri))) {
                            runCatching { FileImport.pdfText(ctx, uri, dir) }.getOrNull() ?: FileImport.pdf(ctx, uri, dir, maxOf(detail.maxSide, 1024))
                        } else {
                            FileImport.file(ctx, uri, dir)
                        }
                        else -> MediaImport.audio(ctx, uri, dir, Settings.MAX_SOUND_SECONDS)
                    }
                }
                runOnUiThread {
                    preparing = (preparing - 1).coerceAtLeast(0)
                    result.onSuccess { a ->
                        if (app.chat.conversation.id != chatId) {
                            // another chat was opened meanwhile; the files are in this one's folder
                            app.chats.deleteFiles(chatId, listOf(a))
                            return@onSuccess
                        }
                        app.chat.draftAttachments.add(a)
                        if (a.kind == "audio" && a.durationMs >= Settings.MAX_SOUND_SECONDS * 1000L - 500) {
                            toast("Only the first ${Settings.MAX_SOUND_SECONDS} seconds are kept; that is as much as the model hears at once.")
                        }
                    }.onFailure { e -> toast(e.message) }
                    if (!isDestroyed) {
                        refreshDraft()
                        updateSend()
                    }
                }
            }
        }
    }

    private fun openCamera() {
        val dir = java.io.File(cacheDir, "camera").apply { mkdirs() }
        val dayAgo = System.currentTimeMillis() - 24L * 3600_000
        dir.listFiles()?.filter { it.lastModified() < dayAgo }?.forEach { it.delete() }
        val f = java.io.File(dir, "photo-${System.currentTimeMillis()}.jpg")
        cameraFile = f
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
        try {
            takePhoto.launch(uri)
        } catch (e: android.content.ActivityNotFoundException) {
            cameraFile = null
            toast("This phone has no camera app to take the photo.")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // the camera app can outlive this screen: the photo is still found when it comes back
        cameraFile?.let { outState.putString(STATE_CAMERA, it.absolutePath) }
    }

    private fun record() {
        val rec = SoundRecorder(Settings.MAX_SOUND_SECONDS)
        if (!rec.start()) {
            toast("The microphone could not be started.")
            return
        }
        val label = text("Recording… 0:00", 18f).apply { gravity = Gravity.CENTER }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(8))
            addView(label, lp(MATCH, WRAP))
            addView(text("Up to ${Settings.MAX_SOUND_SECONDS} seconds. Tap Done when you have finished.", 13f, Palette.text3).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, 0)
            }, lp(MATCH, WRAP))
        }
        val tick = object : Runnable {
            override fun run() {
                val secs = rec.seconds
                label.text = if (rec.isRecording) "Recording… ${Thumbs.duration((secs * 1000).toLong())}"
                else "Stopped at ${Thumbs.duration((secs * 1000).toLong())}, the longest a model hears at once"
                if (rec.isRecording) label.postDelayed(this, 200)
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Record sound")
            .setView(box)
            .setCancelable(false)
            .setPositiveButton("Done") { _, _ ->
                label.removeCallbacks(tick)
                val f = MediaImport.newSoundFile(app.chat.mediaDir())
                val ms = rec.stop(f)
                if (ms > 0) {
                    app.chat.draftAttachments.add(Attachment("audio", listOf(f.absolutePath), durationMs = ms))
                    refreshDraft()
                    updateSend()
                } else {
                    f.delete()
                    toast("Nothing was recorded.")
                }
            }
            .setNegativeButton("Cancel") { _, _ ->
                label.removeCallbacks(tick)
                rec.cancel()
            }
            .show()
        label.post(tick)
    }

    private fun refreshDraft() {
        draftRow.removeAllViews()
        for (a in app.chat.draftAttachments.toList()) {
            draftRow.addView(Thumbs.tile(this, a, 64, onClick = { Thumbs.show(this, a) }, onRemove = {
                app.chat.removeDraftAttachment(a)
                refreshDraft()
                updateSend()
            }), lp(WRAP, WRAP).apply { marginEnd = dp(8) })
        }
        if (preparing > 0) {
            draftRow.addView(text("Preparing…", 13f, Palette.text3).apply {
                gravity = Gravity.CENTER
                background = rounded(Palette.surface2, dp(10).toFloat(), dp(1), Palette.border)
                setPadding(dp(10), 0, dp(10), 0)
            }, lp(WRAP, dp(64)))
        }
        draftScroll.visibility = if (draftRow.childCount > 0) View.VISIBLE else View.GONE
    }

    override fun onResume() {
        super.onResume()
        if (lookOf() != look) {
            recreate()
            return
        }
        applyEnterKey()
        val opts = renderOptions()
        if (opts != adapter.options) {
            adapter.options = opts
            adapter.reset()
        }
        app.models.poll()
        app.reloadIfNeeded()
        // (web search may have been turned on or off in Settings)
        updateWeb()
        refreshAll()
    }

    /** The thinking button: shown for a model that can think, lit while thinking is on. */
    /** A small pill under the text: an icon and a word, lit while what it stands for is on. */
    private fun chip(icon: Int, label: String, onClick: () -> Unit): TextView = text(label, 13f, Palette.text2, bold = true).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), 0, dp(12), 0)
        compoundDrawablePadding = dp(6)
        tag = icon
        setOnClickListener { onClick() }
        pressable()
    }

    private fun lightChip(c: TextView, on: Boolean, label: String) {
        val color = if (on) Palette.accent else Palette.text3
        c.text = label
        c.setTextColor(color)
        val d = ContextCompat.getDrawable(this, c.tag as Int)?.mutate()?.apply { setTint(color); setBounds(0, 0, dp(16), dp(16)) }
        c.setCompoundDrawablesRelative(d, null, null, null)
        c.background = if (on) rounded(androidx.core.graphics.ColorUtils.setAlphaComponent(Palette.accent, 0x2E), dp(17).toFloat())
        else rounded(0, dp(17).toFloat(), dp(1), androidx.core.graphics.ColorUtils.setAlphaComponent(Palette.borderStrong, 0x80))
    }

    private fun updateWeb() {
        val s = app.settings
        lightChip(webButton, s.webSearch, if (!s.webSearch) "Search" else if (s.webAlways) "Always" else "Auto")
        webButton.contentDescription = when {
            !s.webSearch -> "Web search is off. Tap to turn it on."
            s.webAlways -> "Every message is searched on the web. Tap to turn web search off."
            else -> "Messages that need facts are searched on the web. Tap to search every message."
        }
    }

    /** Off, then Auto (only what needs facts), then Always, then off again. */
    private fun cycleWebSearch() {
        val s = app.settings
        when {
            !s.webSearch -> { s.webAlways = false; setWebSearch(true) }
            !s.webAlways -> { s.webAlways = true; updateWeb(); note("Web search: always. Every message is searched.") }
            else -> { s.webAlways = false; setWebSearch(false) }
        }
    }

    private fun updateThink() {
        val loaded = app.engine.loaded
        val can = loaded != null && loaded.info.supportsThinking && app.models.find(loaded.key)?.catalog?.noThinking != true
        thinkButton.visibility = if (can) View.VISIBLE else View.GONE
        val on = app.settings.thinking
        lightChip(thinkButton, on, "Think")
        thinkButton.contentDescription = if (on) "Thinking is on. Tap to answer straight away." else "Thinking is off. Tap to think before answering."
    }

    private fun toggleThinking() {
        val s = app.settings
        s.thinking = !s.thinking
        updateThink()
        note(if (s.thinking) "Thinking on: it thinks first (up to ${s.thinkingBudget} tokens), better on hard questions."
            else "Thinking off: it answers straight away, with fewer tokens.")
    }

    /**
     * Turns web search on or off for the messages you send. The first time, it says what goes
     * online and asks; Offline only (Settings) keeps it off.
     */
    private fun setWebSearch(on: Boolean) {
        val s = app.settings
        if (on && s.offlineOnly) {
            toast("Offline only is on (Settings, Privacy and data), so Nyx does not go online.")
            return
        }
        if (on && !s.webConsent) {
            val engine = when (s.webEngineNow()) {
                is app.offlineai.chat.data.WebSearch.Engine.Brave -> "Brave Search"
                is app.offlineai.chat.data.WebSearch.Engine.SearXNG -> "your SearXNG server"
                else -> "DuckDuckGo and Bing"
            }
            AlertDialog.Builder(this)
                .setTitle("Search the web?")
                .setMessage("While web search is on, each message you send goes to $engine as a search, and the top pages " +
                    "it finds are downloaded and read here on the phone. The model answers from them, and the pages are " +
                    "listed under your message.\n\nNo account and no history: only the search and the page downloads go " +
                    "online. Your chats stay on the phone. Tap the globe in the message box to turn it off.")
                .setPositiveButton("Turn on") { _, _ ->
                    s.webConsent = true
                    setWebSearch(true)
                }
                .setNegativeButton("Not now", null)
                .show()
            return
        }
        s.webSearch = on
        updateWeb()
        note(if (!on) "Web search off: nothing leaves the phone."
            else if (s.webAlways) "Web search: always. Every message is searched."
            else "Web search: auto. Questions that need facts are searched.")
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // only the theme can need a rebuild; rotation and keyboards are handled in place
        Palette.apply(this, app.settings)
        if (lookOf() != look) recreate()
    }

    private fun renderOptions() = RenderOptions(
        markdown = app.settings.markdown,
        wrapCode = app.settings.codeWrap,
        highlight = app.settings.syntaxHighlight,
        fontScale = app.settings.fontScale,
    )

    private fun showMessage(title: String, message: String, details: String?) {
        val b = AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null)
        if (details != null) b.setNeutralButton("Copy details") { _, _ -> copyText("details", details) }
        b.show()
    }

    private fun onSendOrStop() {
        if (dictation != null) {
            // done speaking: the last words come in a moment
            send.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            dictation?.stop()
            return
        }
        if (voice.state == VoiceLoop.State.SPEAKING) {
            // cut the reading short to answer
            send.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            ReadAloud.stop()
            voice.spoken()
            return
        }
        if (app.chat.generating) {
            send.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            if (voice.state == VoiceLoop.State.WAITING) voiceStopped = true
            app.chat.stop()
            return
        }
        if (app.engine.loaded == null) {
            startActivity(Intent(this, ModelsActivity::class.java))
            return
        }
        val text = input.text.toString()
        if (preparing > 0) {
            toast("Wait a moment: the attachments are still being prepared.")
            return
        }
        if (text.isBlank() && app.chat.draftAttachments.isEmpty()) {
            if (canDictate) dictate()
            return
        }
        sendNow(text)
    }

    /** Sends the message, with the attachments waiting in the composer; false if it could not go. */
    private fun sendNow(text: String): Boolean {
        if (preparing > 0 || (text.isBlank() && app.chat.draftAttachments.isEmpty())) return false
        askForNotificationsOnce()
        scroller.follow()
        // "open settings", "set a timer for 5 minutes"...: done on the phone, without the model
        if (app.chat.draftAttachments.isEmpty() && !app.chat.generating) {
            PhoneActions.run(this, text)?.let { done ->
                app.chat.addLocal(text, done)
                input.setText("")
                return true
            }
        }
        if (!app.chat.send(text)) return false
        send.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        input.setText("")
        refreshDraft()
        return true
    }

    /** Starts talking: from then on what you say is sent and each reply is read aloud. */
    private fun startTalk() {
        if (voice.on) return
        if (app.engine.loaded == null) {
            startActivity(Intent(this, ModelsActivity::class.java))
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            talkAfterPermission = true
            askMicToDictate.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        voice.start()
    }

    /** While talking and waiting for the reply: once it is written, it is read aloud (unless it was stopped). */
    private fun voiceReplyCheck() {
        if (voice.state != VoiceLoop.State.WAITING || app.chat.generating) return
        val last = app.chat.conversation.messages.lastOrNull()
        val readIt = last != null && last.role == "assistant" && !last.error && !voiceStopped
        voiceStopped = false
        voiceReplyId = last?.id
        voice.replied(if (readIt) last?.content.orEmpty() else "")
    }

    private fun refreshVoice() {
        voiceBar.visibility = if (voice.on) View.VISIBLE else View.GONE
        voiceState.text = when (voice.state) {
            VoiceLoop.State.LISTENING -> "Talking: listening…"
            VoiceLoop.State.WAITING -> "Talking: the reply is being written…"
            VoiceLoop.State.SPEAKING -> "Talking: reading the reply aloud. Tap the microphone to answer."
            VoiceLoop.State.OFF -> ""
        }
        refreshAll()
    }

    /** The "writing a reply" notification needs permission on Android 13 and later; asked once. */
    private fun askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33 || !app.settings.backgroundWriting || app.settings.askedNotifications) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        app.settings.askedNotifications = true
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    private fun dictate() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startDictation()
        } else {
            askMicToDictate.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    /** Listens with the phone's offline speech recognition; the words appear in the box as they come. */
    private fun startDictation(): Boolean {
        if (dictation != null || app.chat.generating) return false
        dictationBefore = input.text.toString()
        val d = Dictation(
            this,
            onPartial = { words -> showDictated(words) },
            onDone = { words, error ->
                dictation = null
                if (words.isNotBlank()) showDictated(words)
                endDictation()
                if (voice.on) {
                    // talking: what was said goes out as a message
                    when (error) {
                        null -> voice.heard(if (words.isNotBlank()) input.text.toString() else "")
                        Dictation.NOTHING_HEARD -> {
                            voice.heard("")
                            if (!voice.on) toast("Stopped talking: nothing was heard twice in a row.")
                        }
                        else -> {
                            toast(error)
                            voice.failed()
                        }
                    }
                } else if (error != null) {
                    toast(error)
                }
            },
            onLevel = { level ->
                val scale = 1f + 0.18f * level
                send.animate().scaleX(scale).scaleY(scale).setDuration(90).start()
            },
        )
        val why = d.start()
        if (why != null) {
            toast(why)
            return false
        }
        dictation = d
        send.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        input.hint = "Listening…"
        updateSend()
        return true
    }

    private fun showDictated(words: String) {
        val before = dictationBefore.trimEnd()
        val text = if (before.isEmpty()) words.replaceFirstChar { it.uppercase() } else "$before $words"
        input.setText(text)
        input.setSelection(text.length)
    }

    /** Back to typing; what was heard so far stays in the box. */
    private fun cancelDictation() {
        val d = dictation ?: return
        dictation = null
        d.cancel()
        endDictation()
    }

    private fun endDictation() {
        send.animate().cancel()
        send.scaleX = 1f
        send.scaleY = 1f
        input.hint = composerHint()
        updateSend()
    }

    /** Who you are writing to. */
    private fun composerHint(): String {
        val name = app.engine.loaded?.displayName
        return when {
            dictation != null -> "Listening…"
            // short, so it never wraps: the model's name is at the top already
            name == null -> "Message"
            app.chat.teamSize() > 0 -> "Message the team"
            else -> "Message"
        }
    }

    private fun updateSend() {
        val generating = app.chat.generating
        val listening = dictation != null
        val hasSomething = input.text.isNotBlank() || app.chat.draftAttachments.isNotEmpty()
        val speaking = voice.state == VoiceLoop.State.SPEAKING
        // nothing to send yet: speak it instead
        val mic = !generating && !listening && !hasSomething && preparing == 0 && app.engine.loaded != null && canDictate
        micShown = mic && !voice.on
        val icon = when {
            generating || listening -> R.drawable.ic_stop
            mic || speaking -> R.drawable.ic_mic
            else -> R.drawable.ic_send
        }
        send.setImageDrawable(ContextCompat.getDrawable(this, icon)?.mutate()?.apply { setTint(Palette.onAccent) })
        if (sendIcon != icon) {
            if (sendIcon != 0) Motion.pop(send)
            sendIcon = icon
        }
        send.contentDescription = when {
            generating -> "Stop"
            listening -> "Stop listening"
            speaking -> "Answer now"
            mic -> "Speak a message"
            else -> "Send"
        }
        if (sendListening != listening) {
            sendListening = listening
            send.background = sendBackground(if (listening) Palette.danger else Palette.accent)
        }
        val enabled = generating || listening || mic || speaking || (app.engine.loaded != null && hasSomething && preparing == 0)
        send.alpha = if (enabled) 1f else 0.4f
        send.isEnabled = enabled || app.engine.loaded == null
    }

    /**
     * The send button's circle: 40 dp inside its 44 dp touch area, so it keeps 8 dp from the box's
     * edge on every side (it sat 4 dp from it and looked pressed against the border).
     */
    private fun sendBackground(color: Int): android.graphics.drawable.Drawable {
        val r = dp(20).toFloat()
        return android.graphics.drawable.InsetDrawable(ripple(rounded(color, r), r), dp(2))
    }

    private fun updateJump() {
        val show = app.settings.jumpButton && adapter.itemCount > 0 && !scroller.isAtBottom()
        val shown = jump.visibility == View.VISIBLE && jump.tag != "hiding"
        if (show && !shown) {
            jump.tag = null
            jump.animate().cancel()
            jump.alpha = 0f
            jump.visibility = View.VISIBLE
            jump.animate().alpha(1f).setDuration(150).start()
        } else if (!show && shown) {
            jump.tag = "hiding"
            jump.animate().cancel()
            jump.animate().alpha(0f).setDuration(120).withEndAction {
                if (jump.tag == "hiding") jump.visibility = View.GONE
            }.start()
        }
    }

    private fun refreshAll() {
        // who you are writing to
        val hint = composerHint()
        if (input.hint?.toString() != hint) input.hint = hint
        refreshHeader()
        refreshEmpty()
        updateSend()
        updateJump()
        updateThink()
        val keepOn = voice.on || (app.settings.keepScreenOn && (app.chat.generating || app.engine.isLoading))
        if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun refreshEmpty() {
        val noMessages = app.chat.conversation.messages.isEmpty()
        empty.visibility = if (noMessages) View.VISIBLE else View.GONE
        emptyScroll.visibility = empty.visibility
        val loaded = app.engine.loaded
        val ready = loaded != null && app.nativeError == null && !app.engine.isLoading
        if (ready && noMessages) fillStarters()
        starters.visibility = if (ready) View.VISIBLE else View.GONE
        val title = if (ready && app.chat.conversation.characterName.isBlank()) greeting() else "Nyx"
        if (emptyTitle.text.toString() != title) emptyTitle.text = title
        talk.visibility = if (starters.visibility == View.VISIBLE && canDictate && !voice.on) View.VISIBLE else View.GONE
        when {
            app.nativeError != null -> {
                emptyText.text = "The AI engine could not start on this phone."
                emptyButton.visibility = View.GONE
            }
            app.engine.isLoading -> {
                emptyText.text = "Loading ${app.engine.loadingName ?: "the model"}…"
                emptyButton.visibility = View.GONE
            }
            loaded == null -> {
                // finished downloads are moved into place here, so a first model is noticed at once
                val pending = runCatching { app.models.poll() }.getOrDefault(emptyList())
                    .firstOrNull { Catalog.byFile(it.fileName) != null }
                val first = app.firstModel()
                emptyButton.visibility = View.VISIBLE
                when {
                    pending != null -> {
                        val name = Catalog.byFile(pending.fileName)?.name ?: pending.fileName
                        val total = if (pending.total > 0) pending.total else Catalog.byFile(pending.fileName)?.sizeBytes ?: 0L
                        val pct = if (total > 0) (pending.done * 100 / total).toInt() else 0
                        if (pending.fileName == app.settings.lastModelFile) firstPending = pending.fileName
                        emptyText.text = "Downloading $name: $pct% of ${ModelStore.formatBytes(total)}. " +
                            (if (firstPending == pending.fileName) "It loads by itself when it is done; " else "") +
                            "from then on everything runs on this phone, with no internet."
                        emptyButton.text = "See downloads"
                        emptyAction = { startActivity(Intent(this, ModelsActivity::class.java)) }
                        emptyMore.visibility = View.GONE
                    }
                    first != null && app.models.local().isEmpty() -> {
                        val failed = app.models.failures[first.file]
                        emptyText.text = (if (failed != null) "The download stopped: $failed\n\n" else "") +
                            "Download a model to start: once it is on the phone, everything runs here, with no " +
                            "internet. For this phone: ${first.name}, ${ModelStore.formatBytes(first.sizeBytes)}."
                        emptyButton.text = "Download ${first.name}"
                        emptyAction = { startFirstDownload(first) }
                        emptyMore.visibility = View.VISIBLE
                    }
                    else -> {
                        emptyText.text = "Pick a model to start. It downloads once, then everything runs on this phone, with no internet."
                        emptyButton.text = "Choose a model"
                        emptyAction = { startActivity(Intent(this, ModelsActivity::class.java)) }
                        emptyMore.visibility = View.GONE
                    }
                }
            }
            else -> {
                emptyText.text = "Ask anything. Your chats stay on this phone."
                emptyButton.visibility = View.GONE
                emptyMore.visibility = View.GONE
            }
        }
    }

    /**
     * Enter sends (a send key, the text still wrapping over several lines) or starts a new line,
     * as Settings says.
     */
    private fun applyEnterKey() {
        val sends = app.settings.enterSends
        val type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            (if (sends) 0 else InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        if (input.inputType == type) return
        input.inputType = type
        input.imeOptions = if (sends) android.view.inputmethod.EditorInfo.IME_ACTION_SEND else android.view.inputmethod.EditorInfo.IME_ACTION_NONE
        // without the multi-line flag a text field keeps to one line unless told otherwise
        input.setHorizontallyScrolling(false)
        input.maxLines = 6
    }

    /** The models on the phone, to switch to in one tap (the current one ticked), and the full list. */
    private fun switchModel(anchor: View) {
        val local = app.models.local()
        if (local.isEmpty() || app.chat.generating || app.engine.isLoading) {
            startActivity(Intent(this, ModelsActivity::class.java))
            return
        }
        val current = app.engine.loaded?.key
        // one engine picked in Settings: its models (and the one loaded, whatever it is)
        val only = app.settings.engineFilter
        val shown = local.filter { only == null || it.runtime == only || it.file.name == current }
        val sheet = Sheet(this, if (only != null) "Model · ${only.label}" else "Model")
        for (m in shown) {
            val size = ModelStore.formatBytes(m.sizeBytes)
            val engine = if (m.runtime != EngineRuntime.LLAMA) " · ${m.runtime.label}" else ""
            sheet.item(m.displayName, icon = R.drawable.ic_chip, detail = (m.catalog?.maker?.let { "$it · $size" } ?: size) + engine,
                checked = m.file.name == current) { pick(m, current) }
        }
        val team = TeamDialog.summary(app)
        sheet.divider()
            .item("Work together", R.drawable.ic_people, detail = if (team.isEmpty()) "Several answers, then a review" else team) {
                TeamDialog.show(this, app) { refreshAll() }
            }
            .item("All models", R.drawable.ic_download, "Download, add or remove") { startActivity(Intent(this, ModelsActivity::class.java)) }
            .item("Characters", R.drawable.ic_person, "Chat with someone: a storyteller, a tutor, your own") {
                CharactersSheet.show(this, app) { input.setText("") }
            }
            .item("Phones together", R.drawable.ic_phone, "Bigger models across your phones on the same Wi-Fi") {
                startActivity(Intent(this, PhonesActivity::class.java))
            }
            .item("Pictures", R.drawable.ic_image, "Make pictures from words") { openPictures() }
            .item("Tools", R.drawable.ic_translate, "Translate, humanize, summarize, fix grammar, rewrite") {
                startActivity(Intent(this, ToolsActivity::class.java))
            }
            .show()
    }

    private fun pick(m: app.offlineai.chat.data.LocalModel, current: String?) {
        run {
            when {
                m.file.name != current -> {
                    val go = {
                        app.loadModel(m)
                        toast("Loading ${m.displayName}…")
                    }
                    val need = app.estimatedRam(m)
                    val free = app.availableRam()
                    // other phones taking part of it make room the free memory here does not show
                    if (need > free && !app.lowMemoryFor(m) && app.configFor(m).rpc.isEmpty()) {
                        // the same warning as the Models screen gives
                        AlertDialog.Builder(this)
                            .setTitle("This may not fit right now")
                            .setMessage("${m.displayName} needs about ${ModelStore.formatBytes(need)} of memory and " +
                                "${ModelStore.formatBytes(free)} is free. If it does not fit it still loads, but it reads " +
                                "itself from storage on every step and replies crawl. Close other apps first.")
                            .setPositiveButton("Load anyway") { _, _ -> go() }
                            .setNegativeButton("Cancel", null)
                            .show()
                    } else {
                        go()
                    }
                }
            }
        }
    }

    /** The empty screen's one-tap start: the suggested model downloads, then loads by itself. */
    private fun startFirstDownload(m: app.offlineai.chat.data.CatalogModel) {
        if (app.settings.offlineOnly) {
            toast("Offline only is on (Settings), so downloads are off.")
            return
        }
        val free = app.models.freeBytes()
        if (free in 0 until m.sizeBytes + 200_000_000L) {
            toast("Not enough free space: ${m.name} needs ${ModelStore.formatBytes(m.sizeBytes)} and " +
                "${ModelStore.formatBytes(free)} is free.")
            return
        }
        val error = app.models.download(m.url, m.file, m.name)
        if (error != null) {
            toast(error)
            return
        }
        app.settings.lastModelFile = m.file
        firstPending = m.file
        toast("Downloading ${m.name}. It carries on if you leave the app, and loads when it is done.")
        refreshEmpty()
    }

    private fun refreshHeader() {
        val e = app.engine
        val c = app.chat
        val loaded = e.loaded
        // a chat with a character is named after them; the reply footers say which model wrote what
        title.text = c.conversation.characterName.ifBlank { null } ?: loaded?.displayName ?: e.loadingName ?: "Nyx"
        subtitle.setTextColor(Palette.text3)
        val heat = app.currentThermal()
        val hot = (if (heat >= PowerManager.THERMAL_STATUS_MODERATE) " · ${Device.thermalLabel(heat)}, slower" else "") +
            (if (c.thrashing()) " · too big for free memory" else "")
        subtitle.text = when {
            app.nativeError != null -> "Engine unavailable"
            e.phase == EngineController.Phase.LOADING -> "Loading… ${(e.loadProgress * 100).toInt()}%"
            e.phase == EngineController.Phase.WARMING -> "Getting ready…"
            c.generating && c.webStatus != null -> c.webStatus!!
            c.generating && c.mediaIndex == -1 -> "Loading the picture part…"
            c.generating && c.mediaIndex >= 0 && c.mediaTotal > 0 && (c.promptTotal == 0 || c.promptDone < c.promptTotal) ->
                "Looking at attachment ${c.mediaIndex + 1} of ${c.mediaTotal}…$hot"
            c.generating && c.promptTotal > 0 && c.promptDone < c.promptTotal -> "Reading ${c.promptDone} of ${c.promptTotal} tokens${c.promptEtaLabel()}$hot"
            c.generating && c.generated > 1 -> String.format(Locale.US, "Writing · %.1f tok/s", c.tokensPerSecond()) + hot
            // nothing from the model for a while: what is going on, and what to do
            c.generating && android.os.SystemClock.uptimeMillis() - c.replyAskedAt > 20_000 ->
                (if (e.phase == EngineController.Phase.BUSY) "Still starting: the phone is slow right now (■ stops it)" else "Still starting… (■ stops it)") + hot
            c.generating -> "Starting…$hot"
            loaded == null && e.lastError != null -> {
                subtitle.setTextColor(Palette.danger)
                e.lastError
            }
            loaded == null -> "No model loaded · tap to choose"
            else -> "Ready · ${loaded.nCtx} context" + (if (loaded.ctxFitted) " (fit to memory)" else "") +
                (if (loaded.config.lowMemory) " · low memory" else "") +
                (if (loaded.info.nRemoteLayers > 0) " · shared with ${loaded.config.rpc.size} phone${if (loaded.config.rpc.size > 1) "s" else ""}" else "") +
                (if (loaded.info.vision) " · sees pictures" else "") + " · tap to change"
        }
        val showProgress = e.isLoading || (c.generating && c.promptTotal > 0 && c.promptDone < c.promptTotal)
        progress.visibility = if (showProgress) View.VISIBLE else View.INVISIBLE
        progress.isIndeterminate = e.phase == EngineController.Phase.WARMING
        if (!progress.isIndeterminate) {
            progress.progress = when {
                e.phase == EngineController.Phase.LOADING -> (e.loadProgress * 1000).toInt()
                c.promptTotal > 0 -> c.promptDone * 1000 / c.promptTotal
                else -> 0
            }
        }
    }

    // ChatController.Listener

    override fun onMessagesChanged() {
        adapter.submit()
        refreshAll()
        voiceReplyCheck()
    }

    override fun onConversationSwitched() {
        voice.stop()
        adapter.reset()
        scroller.jumpToBottom(smooth = false)
        refreshDraft()
        refreshAll()
    }

    override fun onReplyUpdate() {
        if (!renderPending) {
            renderPending = true
            list.postDelayed(renderReply, app.settings.streamIntervalMs.toLong().coerceIn(0, 1000))
        }
        refreshHeader()
    }

    override fun onStatus() {
        refreshAll()
        // the reply's "Reading…" line
        if (app.chat.generating) onReplyUpdate()
    }

    // EngineController.StateListener

    override fun onEngineState() {
        refreshAll()
        if (talkWhenLoaded && !app.engine.isLoading) {
            talkWhenLoaded = false
            if (app.engine.loaded != null) startTalk()
        }
        // the write-again button depends on whether a model is loaded
        if (!app.chat.generating && adapter.itemCount > 0) adapter.notifyItemChanged(adapter.itemCount - 1)
    }

    /** One of the empty screen's round buttons: an icon in a circle, its name under it. */
    private fun quickAction(icon: Int, label: String, description: String, onClick: () -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(4), 0, dp(4))
            background = ripple(null, dp(16).toFloat())
            contentDescription = description
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(ImageView(this@MainActivity).apply {
                setImageDrawable(ContextCompat.getDrawable(this@MainActivity, icon)?.mutate()?.apply { setTint(Palette.accent) })
                scaleType = ImageView.ScaleType.CENTER
                background = rounded(Palette.surface1, dp(26).toFloat())
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, lp(dp(52), dp(52)))
            addView(text(label, 12f, Palette.text2).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, lp(MATCH, WRAP).apply { topMargin = dp(6) })
            pressable(0.94f)
        }

    /** Four starter cards for this chat, two by two, picked from [STARTERS] the same way each time the chat is shown. */
    private fun fillStarters() {
        val id = app.chat.conversation.id
        if (startersFor == id && starters.childCount > 0) return
        startersFor = id
        starters.removeAllViews()
        val picked = STARTERS.shuffled(java.util.Random(id.hashCode().toLong())).take(4)
        for (row in picked.chunked(2)) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((k, st) in row.withIndex()) {
                line.addView(starterCard(st), lp(0, MATCH, 1f).apply { if (k > 0) marginStart = dp(10) })
            }
            starters.addView(line, lp(MATCH, WRAP).apply { if (starters.childCount > 0) topMargin = dp(10) })
        }
    }

    private fun starterCard(st: Starter): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(14))
        val r = dp(16).toFloat()
        background = ripple(rounded(Palette.surface1, r), r)
        contentDescription = st.prompt
        isClickable = true
        isFocusable = true
        addView(ImageView(this@MainActivity).apply {
            setImageDrawable(ContextCompat.getDrawable(this@MainActivity, st.icon)?.mutate()?.apply { setTint(Palette.accent) })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, lp(dp(20), dp(20)))
        addView(text(st.title, 15f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
            lp(MATCH, WRAP).apply { topMargin = dp(10) })
        addView(text(st.detail, 13f, Palette.text2).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END },
            lp(MATCH, WRAP).apply { topMargin = dp(2) })
        setOnClickListener {
            input.setText(st.prompt)
            input.setSelection(st.prompt.length)
            input.requestFocus()
        }
        pressable(0.96f)
    }

    /** The empty screen's title once a model is ready: a greeting for the time of day. */
    private fun greeting(): String = when (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) {
        in 5..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        in 18..22 -> "Good evening"
        else -> "Up late?"
    }

    private class Starter(val icon: Int, val title: String, val detail: String, val prompt: String)

    companion object {

        /** The app's shortcuts (res/xml/shortcuts.xml). */
        const val ACTION_TALK = "app.offlineai.chat.action.TALK"
        const val ACTION_NEW_CHAT = "app.offlineai.chat.action.NEW_CHAT"
        const val ACTION_SHARED = "app.offlineai.chat.action.SHARED"
        private const val STATE_CAMERA = "camera_file"
        const val EXTRA_SHARED_TEXT = "shared_text"
        const val EXTRA_SHARED_FILES = "shared_files"
        const val EXTRA_SHARED_KINDS = "shared_kinds"
        /** Shared words longer than this are attached as a text file. */
        const val SHARED_WORDS_IN_BOX = 6000

        private val STARTERS = listOf(
            Starter(R.drawable.ic_think, "Explain", "how a rainbow forms, simply", "Explain how a rainbow forms, simply"),
            Starter(R.drawable.ic_sparkle, "Write a poem", "about city lights at night", "Write a short poem about city lights at night"),
            Starter(R.drawable.ic_globe, "Plan a trip", "3 days in Lisbon on a budget", "Plan a 3-day trip to Lisbon on a budget"),
            Starter(R.drawable.ic_chip, "Write code", "a Python function that removes duplicates",
                "Write a Python function that removes duplicates from a list"),
            Starter(R.drawable.ic_think, "Compare", "electric and petrol cars, briefly", "Compare electric and petrol cars in a short table"),
            Starter(R.drawable.ic_sparkle, "Name ideas", "for a cozy coffee shop", "Give me 10 name ideas for a cozy coffee shop"),
            Starter(R.drawable.ic_people, "Practice", "a job interview with me",
                "Act as an interviewer and practice a job interview with me. Ask one question at a time."),
            Starter(R.drawable.ic_translate, "Say it better", "make a message sound friendlier", "Make this message sound friendlier: "),
            Starter(R.drawable.ic_globe, "Plan meals", "a week of easy, cheap dinners", "Plan a week of easy, cheap dinners with a shopping list"),
            Starter(R.drawable.ic_sparkle, "Tell a story", "about a robot learning to paint", "Tell me a short story about a robot learning to paint"),
            Starter(R.drawable.ic_think, "Quiz me", "on world capitals", "Quiz me on world capitals, one question at a time"),
            Starter(R.drawable.ic_chip, "Game idea", "a small game to build in a weekend",
                "Give me 3 ideas for a small mobile game I could build in a weekend"),
        )
    }
}
