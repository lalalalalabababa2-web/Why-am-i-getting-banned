package app.offlineai.chat.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.MimeTypeMap
import android.widget.Toast
import app.offlineai.chat.App
import app.offlineai.chat.data.MediaImport
import java.io.File

/**
 * What other apps send to Nyx: text, a link, pictures, videos, sound or any file shared to it,
 * or words picked in another app and "Ask Nyx" in the menu over them. It opens a new chat with
 * the words in the message box and the files attached, ready for a question; nothing is sent.
 *
 * The shared files are copied in here, where the app's own screens can read them, before the
 * chat opens: the permission to read them was given to this screen only.
 */
class ShareActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // hidden as a game, nothing of the app shows (and this screen is switched off then too)
        if (App.of(this).settings.disguised) {
            finish()
            return
        }
        val words = wordsOf(intent).take(MAX_WORDS)
        val streams = streamsOf(intent).take(MAX_FILES)
        if (words.isBlank() && streams.isEmpty()) {
            Toast.makeText(this, "There was nothing in it that Nyx can read.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        if (streams.isNotEmpty()) Toast.makeText(this, "Adding it to a new chat…", Toast.LENGTH_SHORT).show()
        val ctx = applicationContext
        val type = intent?.type
        Thread({
            val dir = newDir(ctx)
            val files = ArrayList<String>()
            val kinds = ArrayList<String>()
            var failed = 0
            streams.forEachIndexed { i, uri ->
                val f = runCatching { copy(ctx, uri, type, dir, i) }.getOrNull()
                if (f == null) failed++ else {
                    files += f.absolutePath
                    kinds += kindOf(ctx, uri, type, f.name)
                }
            }
            val open = Intent(ctx, MainActivity::class.java)
                .setAction(MainActivity.ACTION_SHARED)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_SHARED_TEXT, words)
                .putStringArrayListExtra(MainActivity.EXTRA_SHARED_FILES, files)
                .putStringArrayListExtra(MainActivity.EXTRA_SHARED_KINDS, kinds)
            runOnUiThread {
                if (failed > 0) {
                    Toast.makeText(ctx, if (failed == 1) "One file could not be read." else "$failed files could not be read.",
                        Toast.LENGTH_LONG).show()
                }
                if (!isDestroyed) {
                    startActivity(open)
                    finish()
                }
            }
        }, "share-in").start()
    }

    companion object {
        /** More than this is attached as a text file rather than put in the message box. */
        const val MAX_WORDS = 400_000
        const val MAX_FILES = 20
        /** The most of one file that is copied in (the chat reads far less of most kinds). */
        private const val MAX_BYTES = 2L shl 30

        /** The words sent: picked text, or a shared text or link with its subject. */
        fun wordsOf(intent: Intent?): String {
            intent ?: return ""
            return when (intent.action) {
                Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty().trim()
                Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                    val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
                    val body = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty()
                    // a page shared from a browser has its title as the subject and its address as the text
                    if (subject.isNotEmpty() && body.isNotEmpty() && !body.contains(subject)) "$subject\n$body"
                    else body.ifEmpty { if (intent.hasExtra(Intent.EXTRA_STREAM)) "" else subject }
                }
                else -> ""
            }
        }

        /** The files sent, one or many. */
        fun streamsOf(intent: Intent?): List<Uri> {
            intent ?: return emptyList()
            val out = ArrayList<Uri>()
            when (intent.action) {
                Intent.ACTION_SEND -> stream(intent)?.let { out += it }
                Intent.ACTION_SEND_MULTIPLE -> out += streams(intent)
            }
            if (out.isEmpty()) {
                val clip = intent.clipData
                if (clip != null && intent.action != Intent.ACTION_PROCESS_TEXT) {
                    for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { out += it }
                }
            }
            return out.distinct()
        }

        @Suppress("DEPRECATION")
        private fun stream(intent: Intent): Uri? =
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri

        @Suppress("DEPRECATION")
        private fun streams(intent: Intent): List<Uri> =
            (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)).orEmpty().filterNotNull()

        /** How the chat takes a file: as a picture, a video, sound, or a file it reads. */
        fun kindOf(context: Context, uri: Uri, sharedType: String?, name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: sharedType?.takeIf { !it.endsWith("/*") }
                ?: sharedType
                ?: ""
            return when {
                // a picture the phone cannot draw (a raw camera file, a Photoshop file) goes in as a file
                mime.startsWith("image/") && ext !in setOf("svg", "psd", "dng", "heics") -> "image"
                mime.startsWith("video/") -> "video"
                mime.startsWith("audio/") -> "audio"
                else -> "file"
            }
        }

        /** A fresh folder for one share; those from earlier shares are cleared out. */
        fun newDir(context: Context): File {
            val root = File(context.cacheDir, "shared-in")
            val dayAgo = System.currentTimeMillis() - 24L * 3600_000
            root.listFiles()?.filter { it.lastModified() < dayAgo }?.forEach { it.deleteRecursively() }
            return File(root, System.currentTimeMillis().toString()).apply { mkdirs() }
        }

        /** Copies one shared file in, under its own name (the chat goes by it). */
        fun copy(context: Context, uri: Uri, sharedType: String?, dir: File, index: Int): File? {
            var name = MediaImport.displayName(context, uri).substringAfterLast('/').replace(Regex("[\\\\:*?\"<>|\\u0000]"), "_").trim()
            if (name.isEmpty() || name == "." || name == "..") name = "shared-${index + 1}"
            if (!name.contains('.')) {
                val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: sharedType
                MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { name += ".$it" }
            }
            var f = File(dir, name.take(120))
            if (f.exists()) f = File(dir, "${index + 1}-${f.name}")
            val input = context.contentResolver.openInputStream(uri) ?: return null
            var total = 0L
            input.use { inp ->
                f.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) break
                        out.write(buf, 0, n)
                    }
                }
            }
            if (total == 0L || total > MAX_BYTES) {
                f.delete()
                return null
            }
            return f
        }
    }
}
