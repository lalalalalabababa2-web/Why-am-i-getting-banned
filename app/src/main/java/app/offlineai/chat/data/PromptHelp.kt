package app.offlineai.chat.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Help with the words of a picture: the chat model turning a few words into a fuller description,
 * ideas to start from, and the words used before.
 */
object PromptHelp {

    /** Ideas for "Surprise me": each one a whole picture, and safe for every model. */
    val ideas = listOf(
        "a lighthouse on a cliff at dusk, waves crashing, warm light in the windows, dramatic sky",
        "a cozy reading nook by a rainy window, soft lamp light, stacked books, a sleeping cat",
        "a red fox in fresh snow, morning light, shallow depth of field, wildlife photo",
        "a floating island with a waterfall pouring into the clouds, fantasy landscape, golden hour",
        "a tiny astronaut exploring a giant mushroom forest, glowing spores, whimsical",
        "a neon-lit street food stall at night in the rain, steam rising, reflections on the road",
        "an old wooden sailboat on a calm turquoise sea, white sand island behind, summer",
        "a steaming cup of coffee on a cafe table, morning sun through the window, film photo",
        "a dragon curled around a mountain peak, storm clouds, lightning, epic fantasy painting",
        "a cute robot watering plants in a greenhouse, soft daylight, Pixar style",
        "a mountain lake at sunrise, mirror reflection, pine trees, mist over the water",
        "a vintage car parked on a desert highway, sunset, long shadows, cinematic",
        "a koi pond seen from above, orange and white fish, lily pads, ripples",
        "a castle in the clouds at night, full moon, stars, a path of light leading to it",
        "a hummingbird drinking from a red flower, frozen wings, macro photo",
        "a busy Caribbean market, colourful fruit stalls, bright sun, people smiling",
        "a treehouse village connected by rope bridges, lanterns at twilight, fantasy",
        "an underwater city with glowing domes, fish swimming past, deep blue light",
        "a samurai standing in a field of red flowers, wind blowing petals, anime style",
        "a sports car drifting on a mountain road at night, tyre smoke, motion blur",
        "a polar bear and its cub on an ice floe, northern lights above",
        "a watercolour of a quiet village by a river, autumn trees, soft colours",
        "a giant whale swimming through the sky above a city, surreal, soft clouds",
        "a bowl of ramen with a soft egg, steam, chopsticks, close up food photo",
        "a lone tree on a hill under the milky way, long exposure, deep blue night",
        "a pirate ship sailing through a storm, huge waves, lanterns swinging, oil painting",
        "a snowy cabin in the woods, smoke from the chimney, warm windows, blue hour",
        "a cyberpunk city skyline at night, flying cars, holograms, rain",
        "a field of sunflowers at sunset, a dirt road through the middle, warm haze",
        "a wise old owl wearing tiny glasses, reading a book by candlelight",
        "a tropical waterfall in a jungle, rainbow in the mist, lush green",
        "a chess board mid-game in a dark room, one beam of light, dramatic shadows",
        "a hot air balloon festival at dawn, dozens of balloons over green hills",
        "a medieval knight's helmet on a wooden table, studio lighting, detailed metal",
        "a cat astronaut floating in a space station, Earth through the window",
        "a bonsai tree on a stone in the middle of a misty lake, calm, minimal",
        "a train crossing a stone bridge through autumn mountains, steam, wide view",
        "a glowing jellyfish in dark water, bioluminescent, macro",
        "a street in Tokyo at cherry blossom time, petals falling, soft pink light",
        "a desert oasis with palm trees and a clear pool, stars overhead",
    )

    /** A random idea, never the one shown just before. */
    fun surprise(previous: String?, random: kotlin.random.Random = kotlin.random.Random.Default): String {
        val pool = ideas.filter { it != previous?.trim() }
        return pool[random.nextInt(pool.size)]
    }

    /** The words of the newest pictures, each once, newest first. */
    fun recent(pictures: List<Picture>, limit: Int = 6): List<String> = pictures
        .map { it.prompt.trim() }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }
        .take(limit)

    fun system(video: Boolean): String = if (video) {
        "You write prompts for a short video generator. Rewrite the user's idea as one detailed prompt in English: " +
            "the subject, what moves and how, the camera movement, the setting, the light and the style, as one " +
            "description of 25 to 60 words. Keep everything the user asked for. Do not add text, signatures or extra " +
            "people. Reply with the prompt only: no quotes, no title, no explanation."
    } else {
        "You write prompts for an image generator. Rewrite the user's idea as one detailed prompt in English: " +
            "the subject first, then the setting, the light, the colours, the framing and the style, as a " +
            "comma-separated description of 25 to 60 words. Keep everything the user asked for. Do not add text, " +
            "signatures or extra people. Reply with the prompt only: no quotes, no title, no explanation."
    }

    /** The request the engine reads (see jni_bridge.cpp), with [sampling] from the model. */
    fun request(words: String, video: Boolean, sampling: Sampling): JSONObject {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system(video)))
            .put(JSONObject().put("role", "user").put("content", words.trim()))
        val s = JSONObject()
            // some variety, but not so much that the words wander off
            .put("temp", minOf(sampling.temp, 0.8f).toDouble()).put("top_p", sampling.topP.toDouble())
            .put("top_k", sampling.topK).put("min_p", sampling.minP.toDouble())
            .put("repeat_penalty", sampling.repeat.toDouble())
            .put("max_tokens", 200).put("seed", -1)
        return JSONObject()
            .put("messages", messages)
            .put("thinking", false)
            .put("now_ms", System.currentTimeMillis())
            .put("sampling", s)
    }

    /**
     * The description out of what the model wrote: no thinking, no "Here is a prompt:" line, no
     * quotes or labels, one line, at most [MAX] characters (cut at a comma or a space). Null when
     * nothing usable is left, so the user's own words stay.
     */
    fun clean(raw: String): String? {
        var t = raw.replace(Regex("(?s)<think>.*?</think>"), "")
            .replace(Regex("(?s)^.*</think>"), "")
            .replace(Regex("(?s)<think>.*$"), "")
        val lines = t.lines().map { it.trim() }.filter { it.isNotEmpty() }
            // a short line ending in a colon is the model introducing its answer
            .filterNot { it.endsWith(":") && it.length < 80 }
            .filterNot { it.startsWith("```") }
        val bullet = Regex("^([-*•]|\\d+[.)])\\s+")
        // a list of parts reads as one description: its items joined with commas
        t = if (lines.size > 1 && lines.all { bullet.containsMatchIn(it) }) lines.joinToString(", ") { it.replace(bullet, "").trimEnd(',', '.') }
        else lines.joinToString(" ") { it.replace(bullet, "") }
        t = t.replace("**", "").replace(Regex("\\s+"), " ").trim()
        t = t.trim('"', '\'', '“', '”', '‘', '’', '`', ' ')
        t = t.replace(Regex("^(?i)(here is |here's )?(an |the |my )?(improved |enhanced |detailed |rewritten |better )?(image |video |picture )?prompt\\s*[:：-]\\s*"), "")
        t = t.trim('"', '\'', '“', '”', '‘', '’', '`', ' ')
        if (t.length > MAX) {
            val cut = t.substring(0, MAX)
            val at = maxOf(cut.lastIndexOf(','), cut.lastIndexOf(' '))
            t = (if (at > MAX / 2) cut.substring(0, at) else cut).trim().trimEnd(',', ';')
        }
        return t.takeIf { it.length >= 3 }
    }

    /** Words for a picture from a chat reply: no markdown, no code, one line, at most [MAX] characters. */
    fun fromText(text: String): String {
        var t = text.replace(Regex("(?s)<think>.*?</think>"), "")
            .replace(Regex("(?s)```.*?```"), " ")
            .replace(Regex("!?\\[([^\\]]*)]\\([^)]*\\)"), "$1")
            .replace(Regex("[*_#>`|~]+"), " ")
            .replace(Regex("\\s+"), " ")
            .replace(Regex("\\s+([.,;:!?])"), "$1").trim()
        if (t.length > MAX) {
            val cut = t.substring(0, MAX)
            val at = maxOf(cut.lastIndexOf(". "), cut.lastIndexOf(", "), cut.lastIndexOf(' '))
            t = (if (at > MAX / 2) cut.substring(0, at) else cut).trim().trimEnd(',', ';', '.')
        }
        return t
    }

    const val MAX = 480
}
