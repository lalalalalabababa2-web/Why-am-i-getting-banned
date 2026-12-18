package app.offlineai.chat.data

import org.json.JSONArray
import java.net.URLEncoder
import java.util.Locale

/**
 * A Hugging Face model page pasted as a link (or its bare id, "owner/name"): which of its files this
 * app can run. The page's file list is read once, when the user asks; nothing else is sent.
 */
object HfRepo {
    class Entry(val path: String, val size: Long) {
        val name: String get() = path.substringAfterLast('/')
        val litert: Boolean get() = name.endsWith(".litertlm", ignoreCase = true)
    }

    /**
     * What the page holds: the models, sorted small to big; its picture support (mmproj), if any; how many
     * split models were left out, and how many LiteRT-LM builds made only for another chip's NPU or a browser.
     */
    class Listing(val models: List<Entry>, val pictures: Entry?, val split: Int, val otherChips: Int = 0)

    private val NOT_MODELS = setOf(
        "datasets", "spaces", "docs", "blog", "models", "api", "settings", "login", "join", "papers",
        "collections", "organizations", "pricing", "enterprise", "learn", "tasks", "search",
    )
    private val NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}$")
    private val OWNER = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,95}$")
    private val SPLIT = Regex("-\\d{5}-of-\\d{5}\\.gguf$", RegexOption.IGNORE_CASE)
    // LiteRT-LM builds compiled for one chip's NPU (MediaTek, Qualcomm, Tensor, Intel, Apple) or for a browser
    private val OTHER_CHIP = Regex("(mt\\d{4}|sm\\d{4}|qcs\\d+|mediatek|qualcomm|tensor_g\\d|npu|coreai|intel_|[-_.]web\\b)", RegexOption.IGNORE_CASE)

    /** "owner/name" from a model page's link, any page inside it (files, a branch), or the bare id; null for anything else. */
    fun repoOf(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() }) return null
        var s = t
        val withScheme = s.startsWith("https://", ignoreCase = true) || s.startsWith("http://", ignoreCase = true)
        s = s.substringAfter("://")
        s = s.removePrefix("www.")
        val onHf = s.startsWith("huggingface.co/", ignoreCase = true) || s.startsWith("hf.co/", ignoreCase = true)
        if (onHf) s = s.substringAfter('/') else if (withScheme || s.contains("://")) return null
        s = s.substringBefore('?').substringBefore('#')
        val parts = s.split('/').filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        // a bare id is exactly owner/name; a link may go on into the model's pages
        if (!onHf && parts.size != 2) return null
        if (parts[0].lowercase(Locale.ROOT) in NOT_MODELS) return null
        if (!OWNER.matches(parts[0]) || !NAME.matches(parts[1])) return null
        return "${parts[0]}/${parts[1]}"
    }

    fun listingUrl(repo: String) = "https://huggingface.co/api/models/$repo/tree/main?recursive=true"

    fun fileUrl(repo: String, path: String): String =
        "https://huggingface.co/$repo/resolve/main/" +
            path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") } + "?download=true"

    /** The page's file list (Hugging Face's tree listing, as JSON) read for what the app can run. */
    fun parse(json: String): Listing {
        val arr = JSONArray(json)
        val models = ArrayList<Entry>()
        val projectors = ArrayList<Entry>()
        var split = 0
        var otherChips = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("type") != "file") continue
            val path = o.optString("path")
            if (path.isEmpty()) continue
            val size = o.optJSONObject("lfs")?.optLong("size", -1L)?.takeIf { it > 0 } ?: o.optLong("size", 0L)
            val low = path.substringAfterLast('/').lowercase(Locale.ROOT)
            when {
                low.endsWith(".gguf") && SPLIT.containsMatchIn(low) -> if (low.contains("-00001-of-")) split++
                low.endsWith(".gguf") && low.contains("mmproj") -> projectors += Entry(path, size)
                low.endsWith(".litertlm") && OTHER_CHIP.containsMatchIn(low) -> otherChips++
                low.endsWith(".gguf") || low.endsWith(".litertlm") -> models += Entry(path, size)
            }
        }
        return Listing(models.distinctBy { it.name }.sortedBy { it.size }, bestProjector(projectors), split, otherChips)
    }

    /** Of several picture-support files, the one a phone does best with: Q8_0, then F16, then BF16, then the smallest. */
    fun bestProjector(list: List<Entry>): Entry? {
        if (list.isEmpty()) return null
        for (tag in listOf("q8_0", "f16", "bf16")) {
            list.filter { it.name.lowercase(Locale.ROOT).contains(tag) }.minByOrNull { it.size }?.let { return it }
        }
        return list.minByOrNull { it.size }
    }

    /** The biggest model that leaves room to run on a phone with [ramBytes] of memory, or the smallest when none does. */
    fun suggested(models: List<Entry>, ramBytes: Long): Entry? {
        if (models.isEmpty()) return null
        val limit = (ramBytes * 0.42).toLong()
        return models.filter { it.size in 1..limit }.maxByOrNull { it.size } ?: models.minByOrNull { it.size }
    }
}
