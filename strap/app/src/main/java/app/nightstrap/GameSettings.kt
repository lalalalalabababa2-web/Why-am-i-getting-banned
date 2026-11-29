package app.nightstrap

/**
 * Roblox's own in-game settings file, GlobalBasicSettings_<n>.xml: graphics quality, frame rate
 * cap, volume, camera sensitivity and the rest of what its Settings menu saves. Found by name in
 * Roblox's folders (the private one needs root), edited in place while Roblox is closed, since
 * Roblox rewrites it from memory when it saves.
 */
object GameSettings {
    val DIRS = listOf("/data/data/${Roblox.PKG}", "/sdcard/Android/data/${Roblox.PKG}")
    const val BACKUP = "/data/local/tmp/GlobalBasicSettings.bak.xml"

    val FIND = "for d in ${DIRS.joinToString(" ")}; do find \"\$d\" -name 'GlobalBasicSettings_*.xml' 2>/dev/null; done | head -n 1"

    data class Prop(val type: String, val name: String, val value: String)

    private const val TYPES = "bool|int|int64|float|double|token|string"
    private val PROP = Regex("<($TYPES)\\s+name=\"([^\"]+)\">([^<]*)</\\1>")

    fun parse(xml: String): List<Prop> =
        PROP.findAll(xml).map { Prop(it.groupValues[1], it.groupValues[2], unescape(it.groupValues[3])) }.toList()

    /** [xml] with the value of [name] replaced; the rest of the file is left byte for byte. */
    fun set(xml: String, name: String, value: String): String {
        val r = Regex("(<($TYPES)\\s+name=\"${Regex.escape(name)}\">)[^<]*(</\\2>)")
        val m = r.find(xml) ?: return xml
        return xml.substring(0, m.range.first) + m.groupValues[1] + escape(value) + m.groupValues[3] + xml.substring(m.range.last + 1)
    }

    fun valid(type: String, v: String): Boolean = when (type) {
        "bool" -> v == "true" || v == "false"
        "int", "int64", "token" -> v.toLongOrNull() != null
        "float", "double" -> v.toDoubleOrNull()?.isFinite() == true
        else -> true
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    /** The settings worth a quick control, when the file has them. */
    class Known(val name: String, val label: String, val options: List<Pair<String, String>>)

    val KNOWN = listOf(
        Known("SavedQualityLevel", "Graphics quality", listOf("Auto" to "0") + (1..10).map { "$it" to "$it" }),
        Known("FramerateCap", "Frame rate cap", listOf("30", "60", "90", "120", "144", "240").map { it to it }),
        Known("MasterVolume", "Volume", listOf("Mute" to "0", "25%" to "0.25", "50%" to "0.5", "75%" to "0.75", "Full" to "1")),
        Known("MouseSensitivity", "Camera sensitivity", listOf("0.2", "0.4", "0.7", "1", "1.5", "2", "3").map { it to it }),
        Known("ReducedMotion", "Reduced motion", listOf("Off" to "false", "On" to "true")),
    )

    /** Where it is, or null. Blocking. */
    fun locate(m: Method): String? = Writer.exec(m, FIND).out.lines().map { it.trim() }
        .firstOrNull { p -> p.endsWith(".xml") && '\'' !in p && DIRS.any { p.startsWith(it) } }

    fun read(m: Method, path: String): String? = Writer.exec(m, "cat '$path'").takeIf { it.ok && it.out.contains("<roblox") }?.out

    /**
     * Closes Roblox, keeps a copy of the old file, and writes into the existing one, so its owner
     * and SELinux label stay Roblox's.
     */
    fun save(m: Method, path: String, xml: String): Exec {
        Writer.noteForceStop()
        return Writer.exec(m, "am force-stop ${Roblox.PKG} </dev/null; cp -f '$path' $BACKUP </dev/null 2>/dev/null; cat > '$path' && echo 'Saved. Roblox uses it next time it opens.'", xml.toByteArray())
    }

    fun restoreBackup(m: Method, path: String): Exec {
        Writer.noteForceStop()
        return Writer.exec(m, "if [ -f $BACKUP ]; then am force-stop ${Roblox.PKG}; cat $BACKUP > '$path' && echo 'Restored the copy from before the last save.'; else echo 'No backup yet' >&2; false; fi")
    }
}
