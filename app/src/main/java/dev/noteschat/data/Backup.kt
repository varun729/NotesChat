package dev.noteschat.data

import dev.noteschat.core.Names
import dev.noteschat.core.WithInstructions
import org.json.JSONException
import org.json.JSONObject

/** What a new phone can't get from the vault or from Google: the instructions, the names for speech, and the settings. */
data class Backup(
    val instructions: String,
    val names: String,
    val reasoning: Boolean,
    val keepRecording: Boolean,
    val useEarlier: Boolean,
    /** The day it was made, as text. */
    val made: String,
) {
    fun encode(): String = JSONObject().put("app", APP).put("version", 1).put("made", made).put("instructions", instructions).put("names", names)
        .put("reasoning", reasoning).put("keepRecording", keepRecording).put("useEarlier", useEarlier).toString(2)

    val ruleCount get() = instructions.lines().count { it.isNotBlank() }
    val nameCount get() = Names.parse(names).size

    companion object {
        private const val APP = "Notes Chat"
        const val MAX_BYTES = 200_000

        /** Null if [text] is not such a file. */
        fun decode(text: String): Backup? = try {
            JSONObject(text.removePrefix("\uFEFF")).takeIf { it.optString("app") == APP }?.run {
                Backup(
                    WithInstructions.clean(getString("instructions")), Names.parse(getString("names")).joinToString("\n"),
                    optBoolean("reasoning", true), optBoolean("keepRecording"), optBoolean("useEarlier"), optString("made").take(40),
                )
            }
        } catch (_: JSONException) {
            null
        }

        /** [now] with the lines of [saved] that it does not have yet, and how many of those found no room. Nothing is taken away. */
        fun addRules(now: String, saved: String): Pair<String, Int> {
            var all = WithInstructions.clean(now)
            var left = 0
            for (line in WithInstructions.clean(saved).lines().filter { it.isNotEmpty() }) {
                if (all.lines().any { it.equals(line, ignoreCase = true) }) continue
                if (WithInstructions.fits(all, line)) all = if (all.isEmpty()) line else "$all\n$line" else left++
            }
            return all to left
        }
    }
}
