package app.offlineai.chat.data

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream

enum class Family { QWEN, GEMMA, LLAMA, LIQUID, MISTRAL, SPARK, OTHER }

/** Sampling a model's makers recommend. */
data class Sampling(val temp: Float, val topP: Float, val topK: Int, val minP: Float, val repeat: Float = 1.0f)

fun Family.recommended(): Sampling = when (this) {
    Family.QWEN -> Sampling(0.6f, 0.95f, 20, 0.0f)
    Family.GEMMA -> Sampling(1.0f, 0.95f, 64, 0.0f)
    Family.LLAMA -> Sampling(0.6f, 0.9f, 40, 0.0f)
    // Liquid's own settings for LFM2.5: low temperature, min-p, a light repeat penalty
    Family.LIQUID -> Sampling(0.3f, 1.0f, 0, 0.15f, 1.05f)
    // Mistral recommends a low temperature for its instruct models
    Family.MISTRAL -> Sampling(0.15f, 1.0f, 0, 0.0f)
    // iFlytek's settings for Spark-X2.6: full temperature, top-p, no top-k
    Family.SPARK -> Sampling(1.0f, 0.95f, 0, 0.0f)
    Family.OTHER -> Sampling(0.7f, 0.95f, 40, 0.05f)
}

/** A file that goes with a model: its picture/sound projector, or a small drafter that speeds it up. */
data class ExtraFile(val file: String, val sizeBytes: Long, val repo: String) {
    val url: String get() = "https://huggingface.co/$repo/resolve/main/$file?download=true"
}

data class CatalogModel(
    val id: String,
    val name: String,
    val maker: String,
    val blurb: String,
    val repo: String,
    val file: String,
    val sizeBytes: Long,     // as published (approximate)
    val family: Family,
    val official: Boolean,
    // Gemma's "E" models keep most of their size in per-layer embeddings that are read a row at
    // a time straight from the file, so they need far less memory than their file size.
    val ple: Boolean = false,
    val large: Boolean = false,
    /** Reads pictures (and [hears] sound) once its projector is downloaded. */
    val pictures: ExtraFile? = null,
    val hears: Boolean = false,
    /** A drafter file for drafting ahead (Gemma 4); optional, added from the model's row. */
    val drafter: ExtraFile? = null,
    /** The file carries its own multi-token-prediction head (Qwen3.5 "MTP" files). */
    val mtp: Boolean = false,
    /** A copy smaller than this is an older download without the MTP head (same file name). */
    val olderBelow: Long = 0,
    /** 8 GB phones it takes to hold it (Phones together); 1 for everything that fits one phone. */
    val phones: Int = 1,
    /**
     * Bytes of the file that stay in memory while it writes (see [GgufScan]); 0: all of it. Less
     * than the file for Gemma's "E" models, whose per-layer embeddings are read a row at a time.
     */
    val memBytes: Long = 0,
    /** Files this entry used to download (heavier or older); a copy still on the phone works and offers the new one. */
    val legacyFiles: List<String> = emptyList(),
    /** Its makers' sampling, when it differs from its family's. */
    val sampling: Sampling? = null,
    /** Made for one job (a Tools task, such as "translate" or "humanize") rather than for chat. */
    val tool: String? = null,
    /** Never thinks, whatever the setting (a model whose template would otherwise think). */
    val noThinking: Boolean = false,
    /** The engine it runs on (llama.cpp unless it is a bitnet.cpp or LiteRT-LM file). */
    val runtime: app.offlineai.chat.engine.Runtime = app.offlineai.chat.engine.Runtime.LLAMA,
    /** The file's name in the repository when that differs from the name it is saved under ([file]). */
    val remoteFile: String? = null,
    /**
     * A model that is a folder of files (MNN): each file in the repository and its size. [file] is
     * then the folder's name (ending in .mnn) and the download fetches every part into it.
     */
    val parts: List<Pair<String, Long>>? = null,
) {
    /** What it keeps in memory while writing, before it is downloaded. */
    val residentBytes: Long get() = if (memBytes > 0) memBytes else sizeBytes

    val url: String get() = "https://huggingface.co/$repo/resolve/main/${remoteFile ?: file}?download=true"
    val page: String get() = "https://huggingface.co/$repo"

    /** Thinks before answering: Qwen3.5 and everything built on it, Gemma 4 and Nemotron Bolt, Spark-X2.6 (not Qwen3-VL Instruct). */
    val thinks: Boolean
        get() = family == Family.SPARK || (family == Family.GEMMA && ("gemma4" in id || "bolt" in id)) ||
            (family == Family.QWEN && "qwen3vl" !in id)

    /** A community copy with its refusals removed. */
    val uncensored: Boolean get() = id.startsWith("abl-")
}

/** Hand-picked GGUF files that fit an 8 GB phone (sizes as published). Every architecture here is one this llama.cpp runs. */
object Catalog {
    private fun qwenPictures(size: String, bytes: Long) = ExtraFile("mmproj-F16.gguf", bytes, "unsloth/Qwen3.5-$size-MTP-GGUF")

    val models = listOf(
        // ---- Google
        // Google's quantization-aware-trained weights (QAT): trained to be stored at 4 bits, so the
        // 4-bit file loses almost nothing, and every weight is Q4_0, the format ARM phones multiply
        // fastest. 4.2 GB instead of 4.98, and 2.6 GB in memory instead of 3.0.
        CatalogModel(
            "gemma4-e4b", "Gemma 4 E4B", "Google",
            "The best all-round model for this phone: chat, writing, code. Google's 4-bit trained version: lighter " +
                "and faster than a plain 4-bit copy, with the same answers. Sees pictures and hears sound once its " +
                "picture support is added.",
            "unsloth/gemma-4-E4B-it-qat-GGUF", "gemma-4-E4B-it-qat-UD-Q4_K_XL.gguf", 4_215_695_776L, Family.GEMMA, true, ple = true,
            pictures = ExtraFile("mmproj-F16.gguf", 990_372_672L, "unsloth/gemma-4-E4B-it-qat-GGUF"), hears = true,
            drafter = ExtraFile("mtp-gemma-4-E4B-it.gguf", 59_678_016L, "unsloth/gemma-4-E4B-it-qat-GGUF"),
            memBytes = 2_620_000_000L, legacyFiles = listOf("gemma-4-E4B-it-Q4_K_M.gguf"),
        ),
        CatalogModel(
            "gemma4-e2b", "Gemma 4 E2B", "Google",
            "Smaller and faster Gemma 4 (Google's 4-bit trained version). Pick this if E4B feels slow or the phone " +
                "runs short of memory. Pictures and sound too.",
            "unsloth/gemma-4-E2B-it-qat-GGUF", "gemma-4-E2B-it-qat-UD-Q4_K_XL.gguf", 2_620_370_976L, Family.GEMMA, true, ple = true,
            pictures = ExtraFile("mmproj-F16.gguf", 985_654_080L, "unsloth/gemma-4-E2B-it-qat-GGUF"), hears = true,
            drafter = ExtraFile("mtp-gemma-4-E2B-it.gguf", 59_235_648L, "unsloth/gemma-4-E2B-it-qat-GGUF"),
            memBytes = 1_290_000_000L, legacyFiles = listOf("gemma-4-E2B-it-Q4_K_M.gguf"),
        ),
        // ---- NVIDIA: Nemotron 3.5 Bolt, built on Gemma 4 E4B (October 2026)
        CatalogModel(
            "nemotron35-bolt-e4b", "Nemotron 3.5 Bolt E4B", "NVIDIA",
            "NVIDIA's phone-sized model, built on Gemma 4 E4B: careful reasoning (it thinks when a question needs it), " +
                "30+ languages, better than Gemma at following instructions and using tools. Sees pictures and hears " +
                "sound once its support is added; has a DFlash drafter for the drafting test.",
            // The 5.06 GB Q4_K_XL file kept 3.5 GB in memory (5- and 6-bit layers): too much for an 8 GB
            // phone with other apps open. This one keeps 2.6 GB (4.25-bit layers) and loses little.
            "unsloth/NVIDIA-Nemotron-3.5-Bolt-E4B-GGUF", "NVIDIA-Nemotron-3.5-Bolt-E4B-UD-Q3_K_XL.gguf", 4_219_133_120L,
            Family.GEMMA, true, ple = true, memBytes = 2_620_000_000L,
            legacyFiles = listOf("NVIDIA-Nemotron-3.5-Bolt-E4B-UD-Q4_K_XL.gguf"),
            pictures = ExtraFile("mmproj-Q8_0.gguf", 559_875_776L, "unsloth/NVIDIA-Nemotron-3.5-Bolt-E4B-GGUF"), hears = true,
            drafter = ExtraFile("dflash-NVIDIA-Nemotron-3.5-Bolt-E4B-Q8_0.gguf", 398_892_256L,
                "unsloth/NVIDIA-Nemotron-3.5-Bolt-E4B-GGUF"),
        ),
        CatalogModel(
            "gemma3-270m", "Gemma 3 270M", "Google",
            "Tiny and very fast. Fine for short replies, rewording and simple questions; it knows little and does not reason.",
            "unsloth/gemma-3-270m-it-GGUF", "gemma-3-270m-it-Q8_0.gguf", 292_000_000L, Family.GEMMA, true,
        ),
        // ---- Alibaba Qwen
        CatalogModel(
            "qwen35-4b", "Qwen3.5 4B", "Alibaba Qwen",
            "The official Qwen3.5 small model. Strong at reasoning and code for its size. Sees pictures.",
            "unsloth/Qwen3.5-4B-MTP-GGUF", "Qwen3.5-4B-Q4_K_M.gguf", 2_830_000_000L, Family.QWEN, true,
            pictures = qwenPictures("4B", 672_000_000L), mtp = true, olderBelow = 2_780_000_000L,
        ),
        CatalogModel(
            "qwen35-2b", "Qwen3.5 2B", "Alibaba Qwen",
            "Half the size of the 4B, so it writes faster and leaves more memory free. Sees pictures.",
            "unsloth/Qwen3.5-2B-MTP-GGUF", "Qwen3.5-2B-Q4_K_M.gguf", 1_330_000_000L, Family.QWEN, true,
            pictures = qwenPictures("2B", 668_000_000L), mtp = true,
        ),
        CatalogModel(
            "qwen35-0.8b", "Qwen3.5 0.8B", "Alibaba Qwen",
            "The smallest Qwen3.5: very fast, sees pictures, good for quick questions and describing photos.",
            "unsloth/Qwen3.5-0.8B-MTP-GGUF", "Qwen3.5-0.8B-Q4_K_M.gguf", 550_000_000L, Family.QWEN, true,
            pictures = qwenPictures("0.8B", 205_000_000L), mtp = true,
        ),
        // ---- iFlytek Spark-X2.6 (October 2026), standard Q4_K_M quantizations (the official files keep the
        // embeddings at 16 bits: 0.7-0.9 GB more for the same model)
        CatalogModel(
            "spark-x26-4b", "Spark-X2.6 4B", "iFlytek",
            "iFlytek's new on-device model (October 2026), made for agent-style work: planning, tool use, long " +
                "instructions and code. Strong reasoning for its size; thinks before answering unless Thinking is off.",
            "bartowski/Spark-X2.6-4B-GGUF", "Spark-X2.6-4B-Q4_K_M.gguf", 2_621_104_768L, Family.SPARK, true,
        ),
        CatalogModel(
            "spark-x26-1.7b", "Spark-X2.6 1.7B", "iFlytek",
            "The small Spark-X2.6: quick and light on memory, with the same thinking and tool skills on a smaller scale.",
            "bartowski/Spark-X2.6-1.7B-GGUF", "Spark-X2.6-1.7B-Q4_K_M.gguf", 1_088_465_824L, Family.SPARK, true,
        ),
        // ---- pictures and video, 2B to 8B: Qwen3-VL and LFM2.5-VL
        CatalogModel(
            "qwen3vl-2b", "Qwen3-VL 2B", "Alibaba Qwen",
            "A small vision model: reads photos, screenshots, documents and video frames and answers about them. Quick on a phone.",
            "Qwen/Qwen3-VL-2B-Instruct-GGUF", "Qwen3VL-2B-Instruct-Q4_K_M.gguf", 1_107_409_952L, Family.QWEN, true,
            pictures = ExtraFile("mmproj-Qwen3VL-2B-Instruct-Q8_0.gguf", 445_053_216L, "Qwen/Qwen3-VL-2B-Instruct-GGUF"),
        ),
        CatalogModel(
            "qwen3vl-4b", "Qwen3-VL 4B", "Alibaba Qwen",
            "Qwen's 4B vision model: sees more detail and reads text in pictures and video frames better than the 2B.",
            "Qwen/Qwen3-VL-4B-Instruct-GGUF", "Qwen3VL-4B-Instruct-Q4_K_M.gguf", 2_497_281_664L, Family.QWEN, true,
            pictures = ExtraFile("mmproj-Qwen3VL-4B-Instruct-Q8_0.gguf", 453_974_304L, "Qwen/Qwen3-VL-4B-Instruct-GGUF"),
        ),
        CatalogModel(
            "qwen3vl-8b", "Qwen3-VL 8B", "Alibaba Qwen",
            "The biggest vision model that fits: the closest look at photos, charts and video frames. Squeezed to about 4 " +
                "bits; it needs most of the free memory, so close other apps first.",
            "unsloth/Qwen3-VL-8B-Instruct-GGUF", "Qwen3-VL-8B-Instruct-IQ4_XS.gguf", 4_581_288_800L, Family.QWEN, true,
            large = true,
            pictures = ExtraFile("mmproj-Qwen3VL-8B-Instruct-Q8_0.gguf", 752_289_728L, "Qwen/Qwen3-VL-8B-Instruct-GGUF"),
        ),
        CatalogModel(
            "lfm25-vl-3b", "LFM2.5-VL 3B", "Liquid AI",
            "Liquid's bigger phone vision model: describes photos and video frames and reads text in pictures, quickly. " +
                "Its DSpark drafter is an optional extra to try with the drafting test; on the ARM and x86 processors " +
                "measured so far it made writing slower, not faster.",
            "LiquidAI/LFM2.5-VL-3B-GGUF", "LFM2.5-VL-3B-Q4_K_M.gguf", 1_674_455_072L, Family.LIQUID, true,
            pictures = ExtraFile("mmproj-LFM2.5-VL-3B-Q8_0.gguf", 583_109_984L, "LiquidAI/LFM2.5-VL-3B-GGUF"),
            drafter = ExtraFile("LFM2.5-VL-3B-DSpark-F16.gguf", 567_205_280L, "LiquidAI/LFM2.5-VL-3B-DSpark-GGUF"),
        ),
        // ---- PrismML: Qwen models rebuilt with weights of -1, 0 or +1 (or 1 bit), so big models get small
        CatalogModel(
            "bonsai2-9b", "Ternary Bonsai 2 9B", "PrismML",
            "Qwen3.5 9B rebuilt so every weight is -1, 0 or +1: the knowledge of a 9B model in 2.6 GB, so it loads easily " +
                "and leaves memory free. Sees pictures.",
            "prism-ml/Ternary-Bonsai-2-9B-gguf", "Ternary-Bonsai-2-9B-Q2_0.gguf", 2_556_640_128L, Family.QWEN, true,
            pictures = ExtraFile("Ternary-Bonsai-2-9B-mmproj-Q8_0.gguf", 624_229_664L, "prism-ml/Ternary-Bonsai-2-9B-gguf"),
        ),
        // ---- Liquid AI LFM3 (October 2026): a new three-part hybrid design, trained with its 4-bit
        // form in mind (QAD), so the Q4_0 file is both the fastest on ARM and close to full quality
        CatalogModel(
            "lfm3-1.7b", "LFM3 1.7B", "Liquid AI",
            "Liquid's newest phone model (October 2026): about 1 GB, quick, good at following instructions, " +
                "summaries, structured answers and tools. Knows less than the 4B models; best for everyday tasks.",
            "LiquidAI/LFM3-1.7B-GGUF", "LFM3-1.7B-QAD-Q4_0.gguf", 1_049_615_680L, Family.LIQUID, true,
            sampling = Sampling(0.1f, 1.0f, 50, 0.0f, 1.1f),
        ),
        CatalogModel(
            "lfm3-vl-2b", "LFM3-VL 2B", "Liquid AI",
            "LFM3 with eyes: describes photos, reads text and screenshots, and looks at video frames. About 1.25 GB " +
                "with its picture support; the quickest way to ask about a photo.",
            "LiquidAI/LFM3-VL-2B-GGUF", "LFM3-VL-2B-QAD-Q4_0.gguf", 1_049_615_648L, Family.LIQUID, true,
            pictures = ExtraFile("mmproj-LFM3-VL-2B-Q8_0.gguf", 203_031_872L, "LiquidAI/LFM3-VL-2B-GGUF"),
            sampling = Sampling(0.1f, 1.0f, 50, 0.0f, 1.1f),
        ),
        // ---- Liquid AI
        CatalogModel(
            "lfm25-1.2b", "LFM2.5 1.2B", "Liquid AI",
            "Built for phones: a hybrid design that reads and writes fast on a CPU. Good for chat and summaries.",
            "LiquidAI/LFM2.5-1.2B-Instruct-GGUF", "LFM2.5-1.2B-Instruct-Q4_K_M.gguf", 731_000_000L, Family.LIQUID, true,
        ),
        CatalogModel(
            "lfm25-vl-1.6b", "LFM2.5-VL 1.6B", "Liquid AI",
            "Liquid's fast phone model with eyes: describes photos, reads text in pictures.",
            "LiquidAI/LFM2.5-VL-1.6B-GGUF", "LFM2.5-VL-1.6B-Q4_K_M.gguf", 731_000_000L, Family.LIQUID, true,
            pictures = ExtraFile("mmproj-LFM2.5-VL-1.6b-Q8_0.gguf", 583_000_000L, "LiquidAI/LFM2.5-VL-1.6B-GGUF"),
        ),
        // ---- Meta
        CatalogModel(
            "llama32-1b", "Llama 3.2 1B", "Meta",
            "Meta's small Llama. Fast and light; fine for everyday chat, weaker at reasoning than newer models.",
            "unsloth/Llama-3.2-1B-Instruct-GGUF", "Llama-3.2-1B-Instruct-Q4_K_M.gguf", 808_000_000L, Family.LLAMA, true,
        ),
        CatalogModel(
            "llama32-3b", "Llama 3.2 3B", "Meta",
            "The bigger small Llama: a steady everyday assistant with good English writing.",
            "unsloth/Llama-3.2-3B-Instruct-GGUF", "Llama-3.2-3B-Instruct-Q4_K_M.gguf", 2_020_000_000L, Family.LLAMA, true,
        ),
        // ---- Mistral, IBM, Microsoft
        CatalogModel(
            "ministral3-3b", "Ministral 3 3B", "Mistral AI",
            "Mistral's phone-sized model: follows instructions closely, many languages, sees pictures.",
            "mistralai/Ministral-3-3B-Instruct-2512-GGUF", "Ministral-3-3B-Instruct-2512-Q4_K_M.gguf", 2_150_000_000L,
            Family.MISTRAL, true,
            pictures = ExtraFile("Ministral-3-3B-Instruct-2512-BF16-mmproj.gguf", 842_000_000L, "mistralai/Ministral-3-3B-Instruct-2512-GGUF"),
        ),
        CatalogModel(
            "granite41-3b", "Granite 4.1 3B", "IBM",
            "IBM's small model, made for summaries, rewriting and structured answers.",
            "unsloth/granite-4.1-3b-GGUF", "granite-4.1-3b-Q4_K_M.gguf", 2_100_000_000L, Family.OTHER, true,
        ),
        CatalogModel(
            "phi4-mini", "Phi-4-mini 3.8B", "Microsoft",
            "Strong at maths, logic and code for its size; plainer at casual chat.",
            "unsloth/Phi-4-mini-instruct-GGUF", "Phi-4-mini-instruct-Q4_K_M.gguf", 2_490_000_000L, Family.OTHER, true,
        ),
        // ---- community fine-tunes of Qwen3.5 4B
        CatalogModel(
            "qwopus35-4b-v3", "Qwopus3.5 4B v3", "Jackrong (community)",
            "Qwen3.5 4B tuned for shorter, steadier reasoning, so less waiting on a phone. Good at code (Kestrel 4B Coder is better).",
            "Jackrong/Qwopus3.5-4B-v3-GGUF", "Qwen3.5-4B.Q4_K_M.gguf", 2_708_800_320L, Family.QWEN, false,
        ),
        // Qwen2.5-Coder: Alibaba's code models (late 2024), answering straight away. Q4_0 and Q3_K_M
        // are the official files; Q4_0 is what ARM phones multiply fastest.
        CatalogModel(
            "qwen25-coder-1.5b", "Qwen2.5 Coder 1.5B", "Alibaba Qwen",
            "The fast small coder: 1 GB, writes about as fast as the 1-2B chat models, and in Qwen's tests passes 71% of " +
                "HumanEval at first try (big models of two years ago did less). Answers straight away, no thinking.",
            "Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF", "qwen2.5-coder-1.5b-instruct-q4_0.gguf", 1_066_227_264L, Family.QWEN, true,
            noThinking = true, sampling = Sampling(0.7f, 0.8f, 20, 0.0f, 1.05f),
        ),
        CatalogModel(
            "qwen25-coder-7b", "Qwen2.5 Coder 7B", "Alibaba Qwen",
            "Qwen's 7B code model (88% of HumanEval at first try in its makers' tests), squeezed to about 3.5 bits to " +
                "fit. Answers straight away, no thinking. Close other apps first.",
            "Qwen/Qwen2.5-Coder-7B-Instruct-GGUF", "qwen2.5-coder-7b-instruct-q3_k_m.gguf", 3_808_391_104L, Family.QWEN, true,
            large = true, noThinking = true, sampling = Sampling(0.7f, 0.8f, 20, 0.0f, 1.05f),
        ),
        CatalogModel(
            "yi-coder-9b", "Yi-Coder 9B", "01.AI",
            "01.AI's 9B code model: 52 programming languages and long files, answers straight away. Squeezed to about " +
                "3.5 bits to fit, so it is slow on a phone: close other apps first.",
            "bartowski/Yi-Coder-9B-Chat-GGUF", "Yi-Coder-9B-Chat-IQ3_M.gguf", 4_055_462_720L, Family.OTHER, true,
            large = true, noThinking = true, sampling = Sampling(0.7f, 0.8f, 20, 0.05f, 1.05f),
        ),
        CatalogModel(
            "kestrel-4b-coder", "Kestrel 4B Coder", "Jackrong (community)",
            "The best fast coder for this phone: Qwen3.5 4B trained on 150,000 coding and tool-use examples from much " +
                "larger models. In its maker's tests it writes working code nearly as often as Qwen3.5 9B (84% of HumanEval " +
                "first time, against 85%) at the speed of a 4B model, and drafts ahead with its own MTP head. Keeps its " +
                "thinking short; sees pictures.",
            "Jackrong/Kestrel-4B-Coder-GGUF", "Kestrel-4B-Coder-Q4_K_M.gguf", 2_783_446_976L, Family.QWEN, false, mtp = true,
            pictures = ExtraFile("mmproj-F16.gguf", 672_423_520L, "Jackrong/Kestrel-4B-Coder-GGUF"),
        ),
        CatalogModel(
            "qwopus35-4b-coder", "Qwopus3.5 4B Coder", "Jackrong (community)",
            "Qwen3.5 4B tuned for coding, debugging and tool use. Experimental.",
            "Jackrong/Qwopus3.5-4B-Coder-MTP-GGUF", "Qwopus3.5-4B-Coder-MTP-Q4_K_M.gguf", 2_783_446_560L, Family.QWEN, false,
            mtp = true,
        ),
        CatalogModel(
            "qwen38-4b", "Qwen3.8 4B", "Empero (community)",
            "Qwen3.5 4B distilled from a much larger Qwen3.8 model. Better general knowledge, slightly weaker at math.",
            "empero-ai/Qwen3.8-4B-GGUF", "Qwen3.8-4B-Q4_K_M.gguf", 2_783_446_304L, Family.QWEN, false,
        ),
        CatalogModel(
            "teichai-qwen35-4b", "Qwen3.5 4B Claude Reasoning", "TeichAI (community)",
            "Qwen3.5 4B trained lightly on reasoning examples. Shorter answers, fewer thinking loops; good for chat.",
            "TeichAI/Qwen3.5-4B-Claude-Opus-Reasoning-Distill-GGUF", "Qwen3.5-4B-Claude-Reasoning.q4_k_m.gguf",
            2_708_805_568L, Family.QWEN, false,
        ),
        CatalogModel(
            "adi-qwen35-4b-glm", "ADI Qwen3.5 4B GLM-5.2", "AdvancedDataIntelligence (community)",
            "Qwen3.5 4B trained on general-knowledge answers from GLM-5.2.",
            "AdvancedDataIntelligence/adi-qwen3.5-4b-glm5.2-general-GGUF", "adi-qwen3.5-4b-glm5.2-general-q4_k_m.gguf",
            2_708_804_064L, Family.QWEN, false,
        ),
        // ---- made for one job (the Tools screen uses them when they are here)
        CatalogModel(
            "index-translate-2b", "Index-Translate 2B", "bilibili Index",
            "A translator, not a chat model: 150 languages, keeps formatting, names and code, understands slang and " +
                "memes. With its picture support it translates the text in a photo or screenshot too. Used by " +
                "Tools, Translate.",
            "IndexTeam/Index-Translate-2B-GGUF", "Index-Translate-2B.Q4_K_M.gguf", 1_312_164_352L, Family.QWEN, true,
            pictures = ExtraFile("Index-Translate-2B.mmproj-Q8_0.gguf", 361_518_144L, "IndexTeam/Index-Translate-2B-GGUF"),
            // its makers' client: greedy, thinking off
            sampling = Sampling(0.0f, 1.0f, 0, 0.0f, 1.0f), tool = "translate", noThinking = true,
        ),
        CatalogModel(
            "humanizer-12b", "Humanizer 12B", "jialinyyzz (community)",
            "Rewrites AI-sounding text (emails, essays, posts; English and Chinese) so it reads like a person wrote " +
                "it, keeping every number, name and quote. A Gemma 4 12B tuned for this one job, squeezed to 2 bits " +
                "(its makers trained for that). Big: close other apps first. Used by Tools, Humanize.",
            "jialinyyzz/humanizer-GGUF", "humanizer-12b-IQ2_XS-QAT.gguf", 3_893_632_896L, Family.GEMMA, false, large = true,
            sampling = Sampling(1.0f, 0.95f, 0, 0.0f, 1.0f), tool = "humanize", noThinking = true,
        ),
        // ---- abliterated: community copies with the refusal direction removed from the weights
        // (huihui-ai's method), quantized by mradermacher or huihui-ai. Same skills as the originals,
        // sometimes a little weaker; they answer things the originals decline.
        CatalogModel(
            "abl-qwen35-4b", "Qwen3.5 4B abliterated", "huihui-ai (community)",
            "Qwen3.5 4B with its refusals removed. Answers what the original declines; otherwise much the same model. Sees pictures.",
            "mradermacher/Huihui-Qwen3.5-4B-abliterated-GGUF", "Huihui-Qwen3.5-4B-abliterated.Q4_K_M.gguf", 2_707_514_688L,
            Family.QWEN, false,
            pictures = ExtraFile("Huihui-Qwen3.5-4B-abliterated.mmproj-f16.gguf", 672_423_552L, "mradermacher/Huihui-Qwen3.5-4B-abliterated-GGUF"),
        ),
        CatalogModel(
            "abl-qwen35-2b", "Qwen3.5 2B abliterated", "huihui-ai (community)",
            "The smaller Qwen3.5 with its refusals removed: faster, lighter, sees pictures.",
            "mradermacher/Huihui-Qwen3.5-2B-abliterated-GGUF", "Huihui-Qwen3.5-2B-abliterated.Q4_K_M.gguf", 1_270_809_024L,
            Family.QWEN, false,
            pictures = ExtraFile("Huihui-Qwen3.5-2B-abliterated.mmproj-f16.gguf", 668_227_200L, "mradermacher/Huihui-Qwen3.5-2B-abliterated-GGUF"),
        ),
        CatalogModel(
            "abl-gemma4-e4b", "Gemma 4 E4B uncensored", "SC117 (community)",
            "Gemma 4 E4B with its refusals removed (Heretic), made from Google's 4-bit trained weights: 4.2 GB, and as " +
                "light and fast as the official E4B. The strongest uncensored all-rounder here. Sees pictures.",
            "SC117/gemma-4-E4B-it-heretic-QAT-GGUF", "gemma-4-E4B-it-heretic-QAT-UD-Q4_K_XL.gguf", 4_255_261_568L,
            Family.GEMMA, false, ple = true, memBytes = 2_660_000_000L,
            pictures = ExtraFile("mmproj-gemma-4-E4B-it-heretic-BF16.gguf", 991_552_320L, "SC117/gemma-4-E4B-it-heretic-QAT-GGUF"),
            legacyFiles = listOf("Huihui-gemma-4-E4B-it-abliterated.Q4_K_M.gguf"),
        ),
        CatalogModel(
            "abl-gemma4-e2b", "Gemma 4 E2B abliterated", "huihui-ai (community)",
            "Gemma 4 E2B (Google's quantization-trained version) with its refusals removed. Faster than E4B. Sees pictures.",
            "huihui-ai/Huihui-gemma-4-E2B-it-qat-q4_0-unquantized-abliterated-GGUF",
            "Huihui-gemma-4-E2B-it-qat-q4_0-unquantized-abliterated-Q4_K.gguf", 3_416_118_240L, Family.GEMMA, false, ple = true,
            memBytes = 1_480_000_000L,
            pictures = ExtraFile("mmproj-model-bf16.gguf", 986_833_408L, "huihui-ai/Huihui-gemma-4-E2B-it-qat-q4_0-unquantized-abliterated-GGUF"),
        ),
        CatalogModel(
            "abl-spark-x26-4b", "Spark-X2.6 4B abliterated", "FrostWolfAI (community)",
            "Spark-X2.6 4B with its refusals removed (a small edit to a few layers, made with Heretic). Answers what the " +
                "original declines; otherwise the same model.",
            "FrostWolfAI/Spark-X2.6-4B-abliterated-GGUF", "Spark-X2.6-4B-abliterated-Q4_K_M.gguf", 2_600_225_408L,
            Family.SPARK, false,
        ),
        CatalogModel(
            "abl-qwen3vl-8b", "Qwen3-VL 8B abliterated", "huihui-ai (community)",
            "Qwen3-VL 8B with its refusals removed: looks at photos and video frames and answers what the original declines. " +
                "About 4 bits; close other apps first.",
            "mradermacher/Huihui-Qwen3-VL-8B-Instruct-abliterated-GGUF", "Huihui-Qwen3-VL-8B-Instruct-abliterated.IQ4_XS.gguf",
            4_593_298_432L, Family.QWEN, false, large = true,
            pictures = ExtraFile("Huihui-Qwen3-VL-8B-Instruct-abliterated.mmproj-Q8_0.gguf", 752_290_176L,
                "mradermacher/Huihui-Qwen3-VL-8B-Instruct-abliterated-GGUF"),
        ),
        CatalogModel(
            "abl-llama32-3b", "Llama 3.2 3B abliterated", "huihui-ai (community)",
            "Meta's Llama 3.2 3B with its refusals removed. A plain, steady chat model.",
            "mradermacher/Llama-3.2-3B-Instruct-abliterated-GGUF", "Llama-3.2-3B-Instruct-abliterated.Q4_K_M.gguf", 2_241_004_512L,
            Family.LLAMA, false,
        ),
        CatalogModel(
            "abl-lfm3-1.7b", "LFM3 1.7B uncensored", "AtomicChat (community)",
            "Liquid's LFM3 1.7B with its refusals removed: small, quick, answers what the original declines.",
            "AtomicChat/LFM3-1.7B-Uncensored-GGUF", "LFM3-1.7B-Uncensored-AD-Q4_K_M.gguf", 1_132_208_000L, Family.LIQUID, false,
            sampling = Sampling(0.1f, 1.0f, 50, 0.0f, 1.1f),
        ),
        CatalogModel(
            "abl-lfm25-1.2b", "LFM2.5 1.2B abliterated", "huihui-ai (community)",
            "Liquid's fast phone model with its refusals removed.",
            "mradermacher/Huihui-LFM2.5-1.2B-Instruct-abliterated-GGUF", "Huihui-LFM2.5-1.2B-Instruct-abliterated.Q4_K_M.gguf",
            730_896_000L, Family.LIQUID, false,
        ),
        CatalogModel(
            "abl-qwen35-9b", "Qwen3.5 9B Opus abliterated", "huihui-ai (community)",
            "Qwen3.5 9B tuned on Claude-style reasoning, refusals removed, squeezed to about 3 bits. Smarter on hard " +
                "questions but slower; close other apps first. Sees pictures.",
            "mradermacher/Huihui-Qwen3.5-9B-Claude-4.6-Opus-abliterated-GGUF",
            "Huihui-Qwen3.5-9B-Claude-4.6-Opus-abliterated.Q3_K_S.gguf", 4_259_403_840L, Family.QWEN, false, large = true,
            pictures = ExtraFile("Huihui-Qwen3.5-9B-Claude-4.6-Opus-abliterated.mmproj-Q8_0.gguf", 624_230_080L,
                "mradermacher/Huihui-Qwen3.5-9B-Claude-4.6-Opus-abliterated-GGUF"),
        ),
        // ---- Bigger than 4B: these only fit an 8 GB phone squeezed to about 3 bits, with other apps closed.
        CatalogModel(
            "lfm25-8b-a1b", "LFM2.5 8B-A1B", "Liquid AI",
            "8B of knowledge but only about 1.5B of it works on each word (mixture of experts), so it writes nearly " +
                "as fast as a 1.5B model. Needs most of the free memory.",
            "unsloth/LFM2.5-8B-A1B-GGUF", "LFM2.5-8B-A1B-UD-Q3_K_M.gguf", 3_940_000_000L, Family.LIQUID, true, large = true,
        ),
        CatalogModel(
            "qwen35-9b-iq3", "Qwen3.5 9B (compact)", "Alibaba Qwen",
            "More than twice the size of the 4B models, squeezed to about 3 bits. Smarter on hard questions, " +
                "but slower to write. Close other apps first.",
            "unsloth/Qwen3.5-9B-MTP-GGUF", "Qwen3.5-9B-UD-IQ3_XXS.gguf", 4_300_000_000L, Family.QWEN, true, large = true,
            pictures = qwenPictures("9B", 918_000_000L), mtp = true, olderBelow = 4_150_000_000L,
        ),
        CatalogModel(
            "qwen35-9b-q3km", "Qwen3.5 9B", "Alibaba Qwen",
            "The same 9B model a little less squeezed: better answers, but it fills almost all of an 8 GB phone's " +
                "free memory. Uses low-memory mode automatically.",
            "unsloth/Qwen3.5-9B-GGUF", "Qwen3.5-9B-Q3_K_M.gguf", 4_670_000_000L, Family.QWEN, true, large = true,
            pictures = qwenPictures("9B", 918_000_000L),
        ),
        CatalogModel(
            "ornith15-9b", "Ornith 1.5 9B", "Ornith AI",
            "Qwen3.5 9B grown further by training on its own work: far stronger at code and agent tasks than Qwen3.5 9B " +
                "in its makers' tests. Squeezed to about 3.7 bits to fit; slow, so close other apps first. Sees pictures.",
            "mradermacher/Ornith-1.5-9B-i1-GGUF", "Ornith-1.5-9B.i1-IQ3_M.gguf", 4_415_382_784L, Family.QWEN, true, large = true,
            pictures = ExtraFile("Ornith-1.5-9B.mmproj-Q8_0.gguf", 624_229_472L, "mradermacher/Ornith-1.5-9B-GGUF"),
        ),
        CatalogModel(
            "bonsai-27b", "Bonsai 27B (1-bit)", "PrismML",
            "Qwen3.6 27B with 1-bit weights: a 27B model in 3.8 GB, the most knowledge this phone can hold. The slowest " +
                "model here, and it needs about 4.3 GB of free memory: on an 8 GB phone close every other app first, " +
                "because if it does not fit it reads itself from storage on every step and crawls. Sees pictures.",
            "prism-ml/Bonsai-27B-gguf", "Bonsai-27B-Q1_0.gguf", 3_803_452_480L, Family.QWEN, true, large = true,
            pictures = ExtraFile("Bonsai-27B-mmproj-Q8_0.gguf", 629_246_880L, "prism-ml/Bonsai-27B-gguf"),
        ),
        // Qwen3-Coder 30B-A3B with a sixth of its experts cut out by Cerebras (REAP), squeezed to about
        // 1.5 bits: a mixture of experts, so only about 3B of its 25B work on each word, and the
        // experts it does not use stay on storage until they are needed.
        CatalogModel(
            "qwen3-coder-reap-25b", "Qwen3 Coder 25B-A3B", "Cerebras REAP (community)",
            "Qwen3-Coder with a quarter of its experts pruned away for code: 25B of coding knowledge, but only about 3B " +
                "at work on each word, so it writes about as fast as a 3B model. Squeezed to about 1.5 bits to fit, so it " +
                "makes more slips than its size suggests: check what it writes. Needs about 5.3 GB: close other apps " +
                "first; a little that does not fit is read from storage. Answers straight away (no thinking).",
            "mradermacher/Qwen3-Coder-REAP-25B-A3B-i1-GGUF", "Qwen3-Coder-REAP-25B-A3B.i1-IQ1_S.gguf", 5_269_427_232L,
            Family.QWEN, false, large = true, noThinking = true, sampling = Sampling(0.7f, 0.8f, 20, 0.0f, 1.05f),
        ),
        CatalogModel(
            "gemma4-12b", "Gemma 4 12B", "Google",
            "The biggest Gemma that fits: Gemma 4 12B squeezed to about 3 bits. Smarter than E4B, sees pictures " +
                "and hears sound, but writes much slower. Close other apps first.",
            "unsloth/gemma-4-12b-it-GGUF", "gemma-4-12b-it-UD-IQ3_XXS.gguf", 4_640_000_000L, Family.GEMMA, true, large = true,
            pictures = ExtraFile("mmproj-F16.gguf", 175_000_000L, "unsloth/gemma-4-12b-it-GGUF"), hears = true,
        ),
        // ---- Too big for one phone: they run across two or three phones on the same Wi-Fi (Phones together).
        CatalogModel(
            "qwen35-27b", "Qwen3.5 27B", "Alibaba Qwen",
            "Qwen3.5's 27B model squeezed to about 2.5 bits: much more knowledge than anything that fits one phone. " +
                "Needs two 8 GB phones on the same Wi-Fi (Phones together). Thinks before answering; sees pictures.",
            "unsloth/Qwen3.5-27B-GGUF", "Qwen3.5-27B-UD-IQ2_XXS.gguf", 8_573_593_504L, Family.QWEN, true, large = true,
            pictures = ExtraFile("mmproj-F16.gguf", 927_607_040L, "unsloth/Qwen3.5-27B-GGUF"), phones = 2,
        ),
        CatalogModel(
            "gemma4-31b", "Gemma 4 31B", "Google",
            "Google's biggest Gemma 4, squeezed to about 2.5 bits. Needs two 8 GB phones on the same Wi-Fi (Phones " +
                "together). Thinks before answering; sees pictures.",
            "unsloth/gemma-4-31B-it-GGUF", "gemma-4-31B-it-UD-IQ2_XXS.gguf", 8_534_295_488L, Family.GEMMA, true, large = true,
            pictures = ExtraFile("mmproj-F16.gguf", 1_198_957_024L, "unsloth/gemma-4-31B-it-GGUF"), phones = 2,
        ),
        CatalogModel(
            "qwopus38-27b-coder", "Qwopus3.8 27B Coder", "Jackrong (community)",
            "Qwen3.8 27B tuned for code, debugging and tool use, with shorter thinking: the strongest coder here. About " +
                "2 bits, 8.9 GB: needs two 8 GB phones on the same Wi-Fi (Phones together). Sees pictures.",
            "bartowski/Jackrong_Qwopus3.8-27B-Coder-Flash-GGUF", "Jackrong_Qwopus3.8-27B-Coder-Flash-IQ2_XXS.gguf", 8_881_270_304L,
            Family.QWEN, false, large = true,
            pictures = ExtraFile("mmproj-Jackrong_Qwopus3.8-27B-Coder-Flash-f16.gguf", 927_607_616L, "bartowski/Jackrong_Qwopus3.8-27B-Coder-Flash-GGUF"),
            phones = 2,
        ),
        CatalogModel(
            "bonsai2-27b", "Ternary Bonsai 2 27B", "PrismML",
            "Qwen3.8 27B rebuilt with weights of -1, 0 or +1: the newest 27B model's knowledge in 7.6 GB, and this " +
                "app's own fast kernels for its 2-bit weights. Needs two 8 GB phones on the same Wi-Fi (Phones " +
                "together). Thinks before answering; sees pictures.",
            "prism-ml/Ternary-Bonsai-2-27B-gguf", "Ternary-Bonsai-2-27B-Q2_0.gguf", 7_626_008_928L, Family.QWEN, true, large = true,
            pictures = ExtraFile("Ternary-Bonsai-2-27B-mmproj-Q8_0.gguf", 629_246_976L, "prism-ml/Ternary-Bonsai-2-27B-gguf"),
            phones = 2,
        ),
        CatalogModel(
            "gemma4-26b-a4b", "Gemma 4 26B-A4B", "Google",
            "A mixture of experts: 26B of knowledge, but only about 4B of it works on each word, so it writes about as " +
                "fast as a 4B model. About 3 bits, 10 GB: three 8 GB phones, or two with 12 GB. Sees pictures.",
            "unsloth/gemma-4-26B-A4B-it-GGUF", "gemma-4-26B-A4B-it-UD-IQ2_M.gguf", 10_014_755_296L, Family.GEMMA, true, large = true,
            pictures = ExtraFile("mmproj-F16.gguf", 1_193_058_784L, "unsloth/gemma-4-26B-A4B-it-GGUF"), phones = 3,
        ),
        CatalogModel(
            "qwen35-35b-a3b", "Qwen3.5 35B-A3B", "Alibaba Qwen",
            "A mixture of experts: 35B of knowledge with about 3B at work on each word, so it writes quickly for its " +
                "size. About 2.7 bits, 11.4 GB: three 8 GB phones, or two with 12 GB. Thinks before answering.",
            "unsloth/Qwen3.5-35B-A3B-GGUF", "Qwen3.5-35B-A3B-UD-IQ2_M.gguf", 11_391_613_568L, Family.QWEN, true, large = true,
            pictures = ExtraFile("mmproj-F16.gguf", 899_283_648L, "unsloth/Qwen3.5-35B-A3B-GGUF"), phones = 3,
        ),
        // ---- bitnet.cpp (Microsoft): models trained from the start with weights of -1, 0 or +1
        CatalogModel(
            "bitnet-2b", "BitNet b1.58 2B", "Microsoft",
            "Microsoft's own 1.58-bit model, trained on 4 trillion words with weights of -1, 0 or +1: 2 billion " +
                "parameters in 1.2 GB that write fast on the processor. Runs on bitnet.cpp.",
            "microsoft/bitnet-b1.58-2B-4T-gguf", "bitnet-b1.58-2B-4T-i2_s.gguf", 1_187_801_280L, Family.LLAMA, true,
            runtime = app.offlineai.chat.engine.Runtime.BITNET, remoteFile = "ggml-model-i2_s.gguf", noThinking = true,
        ),
        CatalogModel(
            "falcon-e-3b", "Falcon-E 3B", "TII",
            "TII's 1.58-bit Falcon: 3 billion parameters in 1 GB, good at plain answers and short writing. Runs on bitnet.cpp.",
            "tiiuae/Falcon-E-3B-Instruct-GGUF", "Falcon-E-3B-Instruct-i2_s.gguf", 999_908_608L, Family.OTHER, true,
            runtime = app.offlineai.chat.engine.Runtime.BITNET, remoteFile = "ggml-model-i2_s.gguf", noThinking = true,
        ),
        CatalogModel(
            "falcon-e-1b", "Falcon-E 1B", "TII",
            "The small 1.58-bit Falcon: 670 MB, the quickest model here on bitnet.cpp.",
            "tiiuae/Falcon-E-1B-Instruct-GGUF", "Falcon-E-1B-Instruct-i2_s.gguf", 666_324_256L, Family.OTHER, true,
            runtime = app.offlineai.chat.engine.Runtime.BITNET, remoteFile = "ggml-model-i2_s.gguf", noThinking = true,
        ),
        // ---- LiteRT-LM (Google): Google's own phone builds, on the processor or the graphics chip
        CatalogModel(
            "litert-gemma4-e2b", "Gemma 4 E2B (LiteRT)", "Google",
            "Google's official phone build of Gemma 4 E2B, the one Google AI Edge Gallery runs. 2.6 GB. Runs on " +
                "LiteRT-LM; try the graphics chip in Settings for faster writing.",
            "litert-community/gemma-4-E2B-it-litert-lm", "gemma-4-E2B-it.litertlm", 2_588_147_712L, Family.GEMMA, true,
            runtime = app.offlineai.chat.engine.Runtime.LITERT,
        ),
        CatalogModel(
            "litert-gemma4-e4b", "Gemma 4 E4B (LiteRT)", "Google",
            "Google's official phone build of Gemma 4 E4B: the stronger Gemma, 3.7 GB. Runs on LiteRT-LM.",
            "litert-community/gemma-4-E4B-it-litert-lm", "gemma-4-E4B-it.litertlm", 3_659_530_240L, Family.GEMMA, true,
            runtime = app.offlineai.chat.engine.Runtime.LITERT, large = true,
        ),
        CatalogModel(
            "litert-qwen35-4b-coder", "Qwen3.5 4B 3D Coder (LiteRT)", "LiteRT community",
            "A Qwen3.5 4B tuned for code (it was made for 3D and graphics code, and writes other code well too), " +
                "2.7 GB with a long memory. Runs on LiteRT-LM.",
            "litert-community/Qwen3.5-4B-3D-Coder", "Qwen3.5-4B-3D-Coder_mixed_int4_ekv16384.litertlm", 2_710_552_576L,
            Family.QWEN, false, runtime = app.offlineai.chat.engine.Runtime.LITERT,
        ),
        CatalogModel(
            "litert-lfm25-2.6b", "LFM2.5 2.6B (LiteRT)", "Liquid AI",
            "Liquid's 2.6B in 4 bits, 1.7 GB: quick and good at everyday answers. Runs on LiteRT-LM.",
            "litert-community/LFM2.5-2.6B", "LFM2.5-2.6B_int4_v0200.litertlm", 1_670_201_344L, Family.LIQUID, true,
            runtime = app.offlineai.chat.engine.Runtime.LITERT,
        ),
        CatalogModel(
            "litert-lfm3-1.7b", "LFM3 1.7B (LiteRT)", "Liquid AI",
            "Liquid's newest small model, 1.4 GB. Runs on LiteRT-LM.",
            "litert-community/LFM3-1.7B-LiteRT", "LFM3-1.7B_mixed_int4_ekv4096.litertlm", 1_441_693_696L, Family.LIQUID, true,
            runtime = app.offlineai.chat.engine.Runtime.LITERT,
        ),
        CatalogModel(
            "litert-qwen35-0.8b", "Qwen3.5 0.8B (LiteRT)", "Alibaba Qwen",
            "A tiny Qwen3.5, 965 MB: very fast, for quick questions. Runs on LiteRT-LM.",
            "litert-community/Qwen3.5-0.8B", "Qwen3.5-0.8B_int8.litertlm", 964_657_152L, Family.QWEN, true,
            runtime = app.offlineai.chat.engine.Runtime.LITERT,
        ),
        CatalogModel(
            "litert-qwen3-0.6b", "Qwen3 0.6B (LiteRT)", "Alibaba Qwen",
            "The smallest here, 614 MB. Thinks before answering. Runs on LiteRT-LM.",
            "litert-community/Qwen3-0.6B", "Qwen3-0.6B.litertlm", 613_722_264L, Family.QWEN, true,
            runtime = app.offlineai.chat.engine.Runtime.LITERT,
        ),
        // ---- MNN (Alibaba): models exported to MNN, a folder of files each
        CatalogModel(
            "mnn-qwen3-4b-2507", "Qwen3 4B Instruct 2507 (MNN)", "Alibaba Qwen",
            "Qwen3 4B's July update without the thinking step: strong everyday answers, 2.5 GB. Runs on MNN.",
            "taobao-mnn/Qwen3-4B-Instruct-2507-MNN", "Qwen3-4B-Instruct-2507.mnn", 2_464_179_447L, Family.QWEN, true,
            runtime = app.offlineai.chat.engine.Runtime.MNN, noThinking = true, parts = listOf(
                "config.json" to 407L,
                "llm_config.json" to 3_286L,
                "llm.mnn" to 1_558_936L,
                "llm.mnn.weight" to 2_458_506_930L,
                "tokenizer.mtok" to 4_109_888L,
            ),
        ),
        CatalogModel(
            "mnn-qwen3-1.7b", "Qwen3 1.7B (MNN)", "Alibaba Qwen",
            "The small Qwen3 that can think before answering, 1.1 GB. Runs on MNN.",
            "taobao-mnn/Qwen3-1.7B-MNN", "Qwen3-1.7B.mnn", 1_129_676_680L, Family.QWEN, true,
            runtime = app.offlineai.chat.engine.Runtime.MNN, parts = listOf(
                "config.json" to 457L,
                "llm_config.json" to 4_867L,
                "llm.mnn" to 1_285_272L,
                "llm.mnn.weight" to 1_124_274_658L,
                "tokenizer.mtok" to 4_111_426L,
            ),
        ),
        CatalogModel(
            "mnn-qwen25-coder-1.5b", "Qwen2.5 Coder 1.5B (MNN)", "Alibaba Qwen",
            "A small coder, 880 MB: quick code and fixes. Runs on MNN.",
            "taobao-mnn/Qwen2.5-Coder-1.5B-Instruct-MNN", "Qwen2.5-Coder-1.5B-Instruct.mnn", 874_548_882L, Family.QWEN, true,
            runtime = app.offlineai.chat.engine.Runtime.MNN, noThinking = true, parts = listOf(
                "config.json" to 463L,
                "llm_config.json" to 3_158L,
                "llm.mnn" to 1_243_656L,
                "llm.mnn.weight" to 869_191_922L,
                "tokenizer.mtok" to 4_109_683L,
            ),
        ),
        CatalogModel(
            "mnn-lfm25-1.2b", "LFM2.5 1.2B (MNN)", "Liquid AI",
            "Liquid's quick 1.2B, 660 MB: fast everyday answers. Runs on MNN.",
            "taobao-mnn/LFM2.5-1.2B-Instruct-MNN", "LFM2.5-1.2B-Instruct.mnn", 661_406_896L, Family.LIQUID, true,
            runtime = app.offlineai.chat.engine.Runtime.MNN, noThinking = true, parts = listOf(
                "config.json" to 244L,
                "llm_config.json" to 6_284L,
                "llm.mnn" to 943_296L,
                "llm.mnn.weight" to 658_786_306L,
                "tokenizer.mtok" to 1_670_766L,
            ),
        ),
        CatalogModel(
            "mnn-minicpm5-1b", "MiniCPM5 1B (MNN)", "OpenBMB",
            "OpenBMB's MiniCPM5, 630 MB, made for phones. Runs on MNN.",
            "taobao-mnn/MiniCPM5-1B-MNN", "MiniCPM5-1B.mnn", 625_820_270L, Family.OTHER, true,
            runtime = app.offlineai.chat.engine.Runtime.MNN, noThinking = true, parts = listOf(
                "config.json" to 295L,
                "llm_config.json" to 9_863L,
                "llm.mnn" to 1_320_488L,
                "llm.mnn.weight" to 495_615_626L,
                "tokenizer.mtok" to 3_536_398L,
                "embeddings_int4.bin" to 125_337_600L,
            ),
        ),
    )

    fun byFile(file: String): CatalogModel? = models.firstOrNull { it.file == file }

    /** The entry that used to download [file] before it moved to a lighter or better one. */
    fun byLegacyFile(file: String): CatalogModel? = models.firstOrNull { file in it.legacyFiles }
}

/**
 * A .gguf file in the app's model folder. [legacy]: a file the catalog entry [catalog] used to
 * download (it still works; the Models screen offers the lighter one).
 */
data class LocalModel(val file: File, val catalog: CatalogModel?, val legacy: Boolean = false) {
    val ple: Boolean get() = runtime == app.offlineai.chat.engine.Runtime.LLAMA &&
        (catalog?.ple ?: Regex("gemma-?[34]n?-e[24]b", RegexOption.IGNORE_CASE).containsMatchIn(file.name))

    /** The engine that reads it: the catalog's word, else what the file is. */
    val runtime: app.offlineai.chat.engine.Runtime
        get() = catalog?.runtime ?: when {
            file.name.endsWith(".litertlm", ignoreCase = true) -> app.offlineai.chat.engine.Runtime.LITERT
            file.isDirectory -> app.offlineai.chat.engine.Runtime.MNN
            file.name.contains("i2_s", ignoreCase = true) -> app.offlineai.chat.engine.Runtime.BITNET
            else -> app.offlineai.chat.engine.Runtime.LLAMA
        }

    /**
     * What stays in memory while it writes: read from the file's tensor table (exact), or failing
     * that the catalog's figure for its current file, or the whole file.
     */
    val memBytes: Long
        get() = (if (file.isFile && file.name.endsWith(".gguf", ignoreCase = true)) GgufScan.footprint(file)?.residentBytes else null)
            ?: catalog?.takeIf { !legacy && it.memBytes > 0 }?.memBytes
            ?: if (ple) (sizeBytes * 0.62).toLong() else sizeBytes
    val displayName: String get() = catalog?.name?.let { if (legacy) "$it (older file)" else it } ?: file.name.removeSuffix(".gguf").removeSuffix(".litertlm").removeSuffix(".mnn")
    val sizeBytes: Long get() = if (file.isDirectory) file.walkTopDown().filter { it.isFile }.sumOf { it.length() } else file.length()
    val family: Family
        get() = catalog?.family ?: run {
            val n = file.name.lowercase()
            when {
                "gemma" in n -> Family.GEMMA
                "qwen" in n || "qwopus" in n -> Family.QWEN
                "llama" in n -> Family.LLAMA
                "lfm" in n -> Family.LIQUID
                "mistral" in n || "ministral" in n -> Family.MISTRAL
                "spark" in n -> Family.SPARK
                else -> Family.OTHER
            }
        }

    /** Where its companion files live: models/extras/<model file>/. */
    val extrasDir: File get() = File(file.parentFile, "extras/${file.name}")
    val picturesFile: File get() = File(extrasDir, "mmproj.gguf")
    val drafterFile: File get() = File(extrasDir, "drafter.gguf")
    val hasPictures: Boolean get() = picturesFile.isFile
    val hasDrafter: Boolean get() = drafterFile.isFile

    /** Downloaded before the catalog switched to the file with the MTP head (same name, smaller). */
    val isOlderCopy: Boolean get() = !legacy && (catalog?.olderBelow ?: 0L) > 0 && file.length() in 1 until catalog!!.olderBelow
}

data class DownloadState(
    val fileName: String,
    val status: Int,      // DownloadManager.STATUS_*
    val done: Long,
    val total: Long,
    val reason: Int,
)

/**
 * The models on this phone and the downloads in progress. Files live in the app's own
 * external folder (Android/data/app.offlineai.chat/files/models). Downloads are handed to
 * Android's download manager, so they carry on with the app closed and resume after a dropped
 * connection.
 */
class ModelStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val main = Handler(Looper.getMainLooper())

    val dir: File
        get() = (context.getExternalFilesDir("models") ?: File(context.filesDir, "models")).apply { mkdirs() }

    /** The last thing that went wrong with a download or import, per file name. */
    val failures = mutableMapOf<String, String>()

    fun local(): List<LocalModel> =
        (dir.listFiles() ?: emptyArray())
            .filter {
                if (it.isDirectory) mnnComplete(it)
                else it.isFile && (it.name.endsWith(".litertlm", ignoreCase = true) ||
                    it.name.endsWith(".gguf", ignoreCase = true) && !isProjector(it))
            }
            .sortedBy { it.name.lowercase() }
            .map { f ->
                val c = Catalog.byFile(f.name)
                if (c != null) LocalModel(f, c) else Catalog.byLegacyFile(f.name)?.let { LocalModel(f, it, legacy = true) } ?: LocalModel(f, null)
            }

    fun find(fileName: String): LocalModel? = local().firstOrNull { it.file.name == fileName }

    /** An MNN model folder with every part in place and none still downloading. */
    private fun mnnComplete(d: File): Boolean {
        if (!d.name.endsWith(".mnn") || !File(d, "config.json").isFile || isDownloading(d.name)) return false
        val parts = Catalog.byFile(d.name)?.parts ?: return File(d, "llm.mnn").isFile
        return parts.all { (name, _) -> File(d, name).isFile }
    }

    fun freeBytes(): Long = try {
        StatFs(dir.path).availableBytes
    } catch (e: Exception) {
        -1
    }

    fun isDownloading(fileName: String): Boolean =
        prefs.contains(fileName) || (fileName.endsWith(".mnn") && prefs.all.keys.any { it.startsWith("$fileName/") })

    /** Starts a download; returns why it could not start, or null. */
    fun download(url: String, fileName: String, title: String): String? {
        // a folder model (MNN): every part, each its own download
        Catalog.byFile(fileName)?.parts?.let { parts ->
            failures.remove(fileName)
            val c = Catalog.byFile(fileName)!!
            File(dir, fileName).mkdirs()
            for ((part, _) in parts) {
                if (File(dir, "$fileName/$part").isFile) continue
                download("https://huggingface.co/${c.repo}/resolve/main/$part?download=true", "$fileName/$part", title)?.let {
                    cancel(fileName)
                    return it
                }
            }
            return null
        }
        failures.remove(fileName)
        File(dir, "$fileName.part").apply { parentFile?.mkdirs() }.delete()
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(title)
            .setDescription("Model for Nyx")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, "models", "$fileName.part")
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .addRequestHeader("User-Agent", "OfflineAI/0.1 (Android)")
        return try {
            val id = dm.enqueue(request)
            prefs.edit().putLong(fileName, id).apply()
            null
        } catch (e: Exception) {
            "Android's download manager refused the download: ${e.message ?: e}"
        }
    }

    fun cancel(fileName: String) {
        if (fileName.endsWith(".mnn")) {
            prefs.all.keys.filter { it.startsWith("$fileName/") }.forEach { cancel(it) }
            File(dir, fileName).deleteRecursively()
        }
        val id = prefs.getLong(fileName, -1)
        if (id >= 0) runCatching { dm.remove(id) }
        prefs.edit().remove(fileName).apply()
        File(dir, "$fileName.part").delete()
    }

    fun delete(model: LocalModel): Boolean {
        model.extrasDir.deleteRecursively()
        return if (model.file.isDirectory) model.file.deleteRecursively() else model.file.delete()
    }

    /** The download key of a model's companion file ("extras/<model>/mmproj.gguf"). */
    fun companionKey(model: String, kind: String) = "extras/$model/$kind.gguf"

    fun downloadCompanion(modelFile: String, kind: String, c: ExtraFile, title: String): String? {
        File(dir, "extras/$modelFile").mkdirs()
        return download(c.url, companionKey(modelFile, kind), title)
    }

    fun deleteCompanion(model: LocalModel, kind: String) {
        File(model.extrasDir, "$kind.gguf").delete()
    }

    /** Current downloads; finished ones are checked and moved into place on the way. */
    fun poll(): List<DownloadState> {
        val out = mutableListOf<DownloadState>()
        for ((fileName, value) in prefs.all) {
            val id = (value as? Long) ?: continue
            val cursor = try {
                dm.query(DownloadManager.Query().setFilterById(id))
            } catch (e: Exception) {
                null
            } ?: continue
            cursor.use { c ->
                if (!c.moveToFirst()) {
                    // removed outside the app (for example from the notification)
                    prefs.edit().remove(fileName).apply()
                    return@use
                }
                val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                val localUri = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        prefs.edit().remove(fileName).apply()
                        finish(fileName, localUri, total)
                    }
                    DownloadManager.STATUS_FAILED -> {
                        prefs.edit().remove(fileName).apply()
                        runCatching { dm.remove(id) }
                        failures[fileName] = describeFailure(reason)
                        folderOf(fileName)?.let { failures[it] = describeFailure(reason) }
                    }
                    else -> out.add(DownloadState(fileName, status, done, total, reason))
                }
            }
        }
        // a folder model's parts show as one download of the whole folder
        val (inFolders, single) = out.partition { folderOf(it.fileName) != null }
        val folders = inFolders.groupBy { folderOf(it.fileName)!! }.map { (folder, parts) ->
            val c = Catalog.byFile(folder)
            val have = c?.parts?.filter { (p, _) -> File(dir, "$folder/$p").isFile }?.sumOf { it.second } ?: 0L
            DownloadState(
                folder,
                if (parts.any { it.status == DownloadManager.STATUS_RUNNING }) DownloadManager.STATUS_RUNNING else parts.maxOf { it.status }, have + parts.sumOf { it.done },
                c?.sizeBytes ?: parts.sumOf { it.total }, parts.first().reason,
            )
        }
        return single + folders
    }

    private fun folderOf(key: String): String? = key.substringBefore('/', "").takeIf { it.endsWith(".mnn") }

    private fun finish(fileName: String, localUri: String?, serverSize: Long) {
        val part = localUri?.let { Uri.parse(it).path }?.let { File(it) } ?: File(dir, "$fileName.part")
        // The size the server announced is the reference; a file cut short is caught here.
        // the pictures' tiny decoder is not a GGUF file: only its size is checked
        val problem = if (fileName.startsWith("pictures/custom/") || fileName.startsWith("pictures/loras/")) {
            // a picture model or LoRA the user brought: GGUF or safetensors, read again once in place
            if (serverSize > 0 && part.length() != serverSize) "The download is incomplete. Try again." else checkModelFile(part)
        } else if (fileName.endsWith(".safetensors") || fileName.endsWith(".litertlm") || fileName.endsWith(".pth") || folderOf(fileName) != null) {
            if (serverSize > 0 && part.length() != serverSize) "The download is incomplete. Try again." else null
        } else {
            checkGguf(part, if (serverSize > 0) serverSize else null)
        }
        if (problem != null) {
            part.delete()
            failures[fileName] = problem
            return
        }
        val target = File(dir, fileName)
        target.parentFile?.mkdirs()
        target.delete()
        if (!part.renameTo(target)) {
            failures[fileName] = "The finished download could not be moved into place."
        }
    }

    private val projectorCache = mutableMapOf<String, Boolean>()

    /** What the last import did when that was not "a new model" (a projector given to its model); read once. */
    @Volatile private var importNote: String? = null

    fun takeImportNote(): String? = importNote.also { importNote = null }

    /** Whether a .gguf is a picture projector (llama.cpp's mmproj) rather than a model; read once per file version. */
    fun isProjector(file: File): Boolean {
        val key = "${file.path}|${file.length()}|${file.lastModified()}"
        synchronized(projectorCache) { projectorCache[key] }?.let { return it }
        val yes = ggufIsProjector(file)
        synchronized(projectorCache) { projectorCache[key] = yes }
        return yes
    }

    /** Imported GGUF models whose name matches a projector's ("mmproj-bit-4b-grpo-full-F16" and "bit-4b-grpo-full-Q4_K_M"). */
    fun modelsNamedLike(projectorName: String): List<LocalModel> {
        val p = baseName(projectorName)
        if (p.length < 3) return emptyList()
        return local().filter {
            it.file.isFile && it.file.name.endsWith(".gguf", ignoreCase = true) &&
                baseName(it.file.name).let { m -> m.length >= 3 && (m.startsWith(p) || p.startsWith(m)) }
        }
    }

    /** Moves a checked projector into place as [model]'s picture support: what went wrong, or null. */
    private fun attachProjector(projector: File, model: LocalModel): String? {
        model.extrasDir.mkdirs()
        val target = model.picturesFile
        target.delete()
        return if (projector.renameTo(target)) null else "The picture file could not be moved into place."
    }

    /**
     * Copies the projector (mmproj .gguf) the user picked for [model] into place as its picture support, so photos
     * and videos (as frames) work with a model imported from the phone. Runs on its own thread.
     */
    fun importPictures(uri: Uri, model: LocalModel, onProgress: (Long, Long) -> Unit, onDone: (String?) -> Unit) {
        Thread {
            var size = -1L
            try {
                context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (c.moveToFirst() && si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            } catch (e: Exception) {
                // the copy below still works, or says why not
            }
            model.extrasDir.mkdirs()
            val part = File(model.extrasDir, "mmproj.gguf.part")
            val error = try {
                val free = freeBytes()
                if (size > 0 && free in 0 until size + 64L * 1024 * 1024) {
                    "Not enough free space for this file."
                } else {
                    context.contentResolver.openInputStream(uri).use { input ->
                        if (input == null) throw IllegalStateException("The file could not be opened.")
                        pump(input, part, progress(size, onProgress))
                    }
                    checkGguf(part, null)
                        ?: (if (!ggufIsProjector(part)) NOT_PROJECTOR else null)
                        ?: attachProjector(part, model)
                }
            } catch (e: Exception) {
                e.message ?: "The file could not be copied."
            }
            if (error != null) part.delete()
            main.post { onDone(error) }
        }.start()
    }

    /**
     * Copies a .gguf file the user picked into the model folder. A picture projector (mmproj) goes to the one
     * imported model its name matches, as that model's picture support. Runs on its own thread.
     */
    fun import(uri: Uri, onProgress: (Long, Long) -> Unit, onDone: (String?) -> Unit) {
        Thread {
            var name = "model.gguf"
            var size = -1L
            try {
                context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0) name = c.getString(ni) ?: name
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    }
                }
            } catch (e: Exception) {
                // a provider that will not say: the copy below still works, or says why not
            }
            name = safeFileName(name)
            // an MNN model is a folder: zipped it comes in as one file; one of its files alone is not enough
            if (name.endsWith(".zip", ignoreCase = true)) {
                val error = try {
                    importMnnZip(uri, name, size, onProgress)
                } catch (e: Exception) {
                    e.message ?: "The zip could not be read."
                }
                main.post { onDone(error) }
                return@Thread
            }
            if (isMnnPart(name)) {
                main.post { onDone(MNN_ONE_FILE) }
                return@Thread
            }
            // a LiteRT-LM model keeps its own ending; anything else is read as GGUF
            val litert = name.endsWith(".litertlm", ignoreCase = true)
            if (!litert && !name.endsWith(".gguf", ignoreCase = true)) name += ".gguf"
            val part = File(dir, "$name.part")
            val error = try {
                val free = freeBytes()
                if (size > 0 && free in 0 until size + 64L * 1024 * 1024) {
                    "Not enough free space for this file."
                } else {
                    context.contentResolver.openInputStream(uri).use { input ->
                        if (input == null) throw IllegalStateException("The file could not be opened.")
                        part.outputStream().use { out ->
                            val buf = ByteArray(1 shl 20)
                            var copied = 0L
                            var lastReport = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                copied += n
                                if (copied - lastReport > 16L * 1024 * 1024) {
                                    lastReport = copied
                                    val c = copied
                                    main.post { onProgress(c, size) }
                                }
                            }
                        }
                    }
                    (if (litert) null else checkGguf(part, null)) ?: (if (!litert && ggufIsProjector(part)) {
                        val owners = modelsNamedLike(name).filter { it.catalog == null }
                        if (owners.size == 1) {
                            attachProjector(part, owners[0]).also {
                                if (it == null) importNote = "That was picture support: added to ${owners[0].displayName}."
                            }
                        } else {
                            PROJECTOR_ALONE
                        }
                    } else null) ?: run {
                        val target = File(dir, name)
                        target.delete()
                        if (part.renameTo(target)) null else "The file could not be moved into place."
                    }
                }
            } catch (e: Exception) {
                e.message ?: "The file could not be copied."
            }
            if (error != null) part.delete()
            main.post { onDone(error) }
        }.start()
    }

    /** A picked file's name and size, as its provider says (either may be missing). */
    fun nameAndSize(uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = -1L
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0) name = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (e: Exception) {
            // the copy still works without them
        }
        return name to size
    }

    /**
     * Copies a picked file into the models folder as [key] (a picture model or LoRA the user
     * brought), checking it is a GGUF or safetensors file. Runs on its own thread; [onDone] gets
     * what went wrong, or null.
     */
    fun importAs(uri: Uri, key: String, size: Long, onProgress: (Long, Long) -> Unit, onDone: (String?) -> Unit) {
        Thread {
            val target = File(dir, key)
            target.parentFile?.mkdirs()
            val part = File(dir, "$key.part")
            val error = try {
                val free = freeBytes()
                if (size > 0 && free in 0 until size + 64L * 1024 * 1024) {
                    "Not enough free space for this file."
                } else {
                    context.contentResolver.openInputStream(uri).use { input ->
                        if (input == null) throw IllegalStateException("The file could not be opened.")
                        pump(input, part, progress(size, onProgress))
                    }
                    checkModelFile(part) ?: run {
                        target.delete()
                        if (part.renameTo(target)) null else "The file could not be moved into place."
                    }
                }
            } catch (e: Exception) {
                e.message ?: "The file could not be copied."
            }
            if (error != null) part.delete()
            main.post { onDone(error) }
        }.start()
    }

    /** Copies an MNN model folder the user picked (a document tree) into the model folder. Runs on its own thread. */
    fun importMnnFolder(tree: Uri, onProgress: (Long, Long) -> Unit, onDone: (String?) -> Unit) {
        Thread {
            val error = try {
                copyMnnFolder(tree, onProgress)
            } catch (e: Exception) {
                e.message ?: "The folder could not be copied."
            }
            main.post { onDone(error) }
        }.start()
    }

    private fun copyMnnFolder(tree: Uri, onProgress: (Long, Long) -> Unit): String? {
        val cr = context.contentResolver
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        var folder = "model"
        cr.query(DocumentsContract.buildDocumentUriUsingTree(tree, rootId), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) folder = c.getString(0) ?: folder
        }
        val files = mutableListOf<Triple<String, String, Long>>()  // document id, name, size
        cr.query(
            DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId),
            arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(2) == Document.MIME_TYPE_DIR) continue  // the model's files all sit at the top
                val name = safeFileName(c.getString(1) ?: continue)
                if (name.endsWith(".onnx") || name.endsWith(".onnx.data") || name.endsWith(".zip")) continue
                files += Triple(c.getString(0), name, if (c.isNull(3)) 0L else c.getLong(3))
            }
        }
        if (files.none { it.second == "llm.mnn.weight" }) {
            return "This folder has no llm.mnn.weight, so it is not an MNN model. Pick the folder that holds config.json, " +
                "llm.mnn and llm.mnn.weight."
        }
        val total = files.sumOf { it.third }
        if (freeBytes() in 0 until total + 64L * 1024 * 1024) return "Not enough free space for this model (${formatBytes(total)})."
        val tmp = File(dir, safeFileName(folder) + ".folder.part")
        tmp.deleteRecursively()
        tmp.mkdirs()
        try {
            val count = progress(total, onProgress)
            for ((id, name, _) in files) {
                val input = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id)) ?: return "$name could not be opened."
                input.use { pump(it, File(tmp, name), count) }
            }
            return placeMnn(tmp, folder)
        } finally {
            if (tmp.exists()) tmp.deleteRecursively()
        }
    }

    /**
     * An MNN model from a zip (its files at the top, or in one folder at the top) into a model
     * folder named after that folder or the zip. Runs on the caller's thread: what went wrong, or null.
     */
    private fun importMnnZip(uri: Uri, zipName: String, size: Long, onProgress: (Long, Long) -> Unit): String? {
        if (size > 0 && freeBytes() in 0 until size + 64L * 1024 * 1024) return "Not enough free space for this model."
        val tmp = File(dir, "$zipName.part")
        tmp.deleteRecursively()
        tmp.mkdirs()
        var top: String? = null  // the one folder the files sit in, if they do
        try {
            val input = context.contentResolver.openInputStream(uri) ?: return "The file could not be opened."
            val count = progress(size, onProgress)
            ZipInputStream(input.buffered(1 shl 20)).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val parts = e.name.replace('\\', '/').split('/').filter { it.isNotEmpty() }
                    if (e.isDirectory || parts.isEmpty() || parts.size > 2 || ".." in parts || parts[0] == "__MACOSX") continue
                    if (parts.size == 2) {
                        if (top == null) top = parts[0] else if (top != parts[0]) continue
                    }
                    val name = safeFileName(parts.last())
                    if (name.endsWith(".onnx") || name.endsWith(".onnx.data")) continue
                    pump(zip, File(tmp, name), count)
                }
            }
            return placeMnn(tmp, top ?: zipName.substringBeforeLast('.'))
        } finally {
            if (tmp.exists()) tmp.deleteRecursively()
        }
    }

    /** Counts copied bytes into [onProgress] (on the main thread) every 16 MB, never past [total]. */
    private fun progress(total: Long, onProgress: (Long, Long) -> Unit): (Int) -> Unit {
        var copied = 0L
        var reported = 0L
        return { n ->
            copied += n
            if (copied - reported > 16L * 1024 * 1024) {
                reported = copied
                val c = if (total > 0) minOf(copied, total) else copied
                main.post { onProgress(c, total) }
            }
        }
    }

    private fun pump(input: InputStream, to: File, count: (Int) -> Unit) {
        val buf = ByteArray(1 shl 20)
        to.outputStream().use { out ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                count(n)
            }
        }
    }

    /** A copied MNN folder [tmp] checked and moved into place as "<name>.mnn": what went wrong, or null. */
    private fun placeMnn(tmp: File, rawName: String): String? {
        for (need in listOf("config.json", "llm.mnn", "llm.mnn.weight")) {
            if (!File(tmp, need).isFile) {
                return "This is not a whole MNN model: $need is missing. An MNN model is a folder with config.json, " +
                    "llm.mnn and llm.mnn.weight in it."
            }
        }
        try {
            JSONObject(File(tmp, "config.json").readText())
        } catch (e: Exception) {
            return "This MNN model's config.json could not be read."
        }
        val base = safeFileName(rawName).removeSuffix(".mnn")
        val target = File(dir, "$base.mnn")
        if (target.exists()) return "There is already a model called $base here. Delete it first, or rename the folder."
        return if (tmp.renameTo(target)) null else "The model could not be moved into place."
    }

    companion object {
        /** One file of an MNN model: alone it is not enough, the model is the whole folder. */
        fun isMnnPart(name: String): Boolean {
            val n = name.lowercase()
            return n == "config.json" || n == "llm_config.json" || n == "tokenizer.txt" || n == "tokenizer.mtok" ||
                n.endsWith(".mnn") || n.endsWith(".mnn.weight") || n.endsWith(".mnn.json")
        }

        const val PROJECTOR_ALONE = "This is a picture-support file (mmproj), not a model. Find its model in the " +
            "list, tap \"Add picture support (its mmproj file)\" and pick this file there."

        const val NOT_PROJECTOR = "This is not a picture-support file. Pick the model's mmproj .gguf file " +
            "(its name usually starts or ends with mmproj)."

        /**
         * A picture projector (llama.cpp's mmproj) says so in its header: architecture "clip" or type "mmproj".
         * Both come among the first keys, before any array.
         */
        fun ggufIsProjector(file: File): Boolean = try {
            RandomAccessFile(file, "r").use { f ->
                val head = ByteArray(minOf(f.length(), 64L * 1024).toInt())
                f.readFully(head)
                val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                val magic = ByteArray(4)
                b.get(magic)
                if (String(magic, Charsets.US_ASCII) != "GGUF") return@use false
                b.int   // version
                b.long  // tensors
                val kvs = b.long
                fun str(): String {
                    val s = ByteArray(b.long.toInt())
                    b.get(s)
                    return String(s, Charsets.UTF_8)
                }
                var arch: String? = null
                var type: String? = null
                for (i in 0 until minOf(kvs, 16L)) {
                    val key = str()
                    when (b.int) {
                        8 -> {
                            val v = str()
                            if (key == "general.architecture") arch = v
                            if (key == "general.type") type = v
                        }
                        0, 1, 7 -> b.get()
                        2, 3 -> b.short
                        4, 5, 6 -> b.int
                        10, 11, 12 -> b.long
                        else -> break  // an array: the keys looked for come before any
                    }
                    if (arch != null && type != null) break
                }
                arch == "clip" || type == "mmproj"
            }
        } catch (e: Exception) {
            false
        }

        /** A file name without "mmproj" and its precision or quantization ("-F16", "-Q4_K_M"), for matching. */
        fun baseName(fileName: String): String {
            var s = fileName.lowercase().removeSuffix(".gguf")
            s = s.replace(Regex("(^|[-_.])mmproj(?=[-_.]|$)"), "")
            repeat(2) { s = s.replace(Regex("[-_.](i?q\\d[a-z0-9_]*|f16|bf16|f32|fp16)$"), "") }
            return s.trim('-', '_', '.')
        }

        const val MNN_ONE_FILE = "That is one file of an MNN model, and the model is the whole folder. Use " +
            "\"Import an MNN model folder\" and pick the folder, or pick the model's .zip."

        /** A GGUF file starts with these four bytes. */
        fun checkGguf(file: File, expectedSize: Long?): String? {
            if (!file.exists()) return "The downloaded file is missing."
            if (expectedSize != null && expectedSize > 0 && file.length() != expectedSize) {
                return "The download is incomplete (${file.length()} of $expectedSize bytes). Try again."
            }
            return try {
                RandomAccessFile(file, "r").use { f ->
                    val magic = ByteArray(4)
                    f.readFully(magic)
                    if (String(magic, Charsets.US_ASCII) == "GGUF") null
                    else "This is not a GGUF model file. If it came from a link, use the link to the .gguf file itself."
                }
            } catch (e: Exception) {
                "The file could not be read."
            }
        }

        /** A GGUF or safetensors file (what the picture engine reads); why not, or null. */
        fun checkModelFile(file: File): String? {
            if (!file.isFile) return "The file is missing."
            return try {
                RandomAccessFile(file, "r").use { f ->
                    if (f.length() < 1024) return "The file is too small to be a model (the link may lead to a web page)."
                    val head = ByteArray(9)
                    f.readFully(head)
                    if (String(head, 0, 4, Charsets.US_ASCII) == "GGUF") return null
                    var len = 0L
                    for (i in 7 downTo 0) len = (len shl 8) or (head[i].toLong() and 0xff)
                    if (len in 2 until f.length() && head[8] == '{'.code.toByte()) null
                    else "This is not a .safetensors or .gguf model file. If it came from a link, the link has to lead to " +
                        "the file itself (on Hugging Face, the download arrow next to the file; on Civitai, the Download button's link)."
                }
            } catch (e: Exception) {
                "The file could not be read."
            }
        }

        /** Turns a pasted link into a direct file link and a file name, or explains what is wrong. */
        fun parseLink(raw: String): Pair<String, String>? {
            var url = raw.trim()
            if (!url.startsWith("http://") && !url.startsWith("https://")) return null
            // A Hugging Face page link to a file (…/blob/main/x.gguf) downloads the page, not the file.
            url = url.replace("/blob/", "/resolve/")
            val path = Uri.parse(url).path ?: return null  // already decoded
            val name = safeFileName(path.substringAfterLast('/'))
            if (!name.endsWith(".gguf", ignoreCase = true) && !name.endsWith(".litertlm", ignoreCase = true)) return null
            return url to name
        }

        /** A name that stays inside the model folder: no folders in it, not hidden, not empty. */
        fun safeFileName(raw: String): String {
            val base = raw.substringAfterLast('/').substringAfterLast('\\')
            return base.filter { it >= ' ' && it != ':' }.trim().trimStart('.').ifBlank { "model.gguf" }
        }

        fun describeFailure(reason: Int): String = when (reason) {
            DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Not enough free space on the phone."
            DownloadManager.ERROR_HTTP_DATA_ERROR, DownloadManager.ERROR_TOO_MANY_REDIRECTS,
            DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> "The server stopped the download. Try again."
            DownloadManager.ERROR_CANNOT_RESUME -> "The download could not resume. Start it again."
            404 -> "The file was not found at that link."
            401, 403 -> "That file needs a sign-in on its site (Hugging Face or Civitai), so it cannot be downloaded here. " +
                "Download it in your browser and add it from the file instead."
            else -> "The download failed (code $reason)."
        }

        fun formatBytes(bytes: Long): String = when {
            bytes >= 1_000_000_000L -> String.format("%.2f GB", bytes / 1e9)
            bytes >= 1_000_000L -> String.format("%.0f MB", bytes / 1e6)
            bytes >= 1_000L -> String.format("%.0f KB", bytes / 1e3)
            else -> "$bytes B"
        }
    }
}
