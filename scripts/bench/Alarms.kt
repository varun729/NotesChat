import dev.noteschat.core.*
import dev.noteschat.llm.*
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.LocalDateTime

/** Alarm messages with the real model. args: model file, scenarios (message|expected|name, if it matters), "2026-12-28T06:00", with days "2026-12-28T06:00 MON,TUE", or none, time, far, clock */
object Alarms {
    @JvmStatic fun main(a: Array<String>) = runBlocking {
        val engine = GemmaEngine.load(LocalModel.GEMMA, a[0], "", reasoning = true)
        engine.beginTurn(emptyList(), "")
        var right = 0; val lines = File(a[1]).readLines().filter { it.isNotBlank() }
        for (l in lines) {
            val (message, want) = l.split("|"); val name = l.split("|").getOrNull(2); val t = System.nanoTime()
            val found = if (AlarmForm.mayBe(message)) AlarmForm(engine).read(message, LocalDateTime.of(2026, 12, 27, 21, 50)) { "a" } else null
            val got = when {
                found == null -> "none"
                found.card != null -> "${found.card!!.at}" + (if (found.card!!.days.isEmpty()) "" else " " + found.card!!.days.sorted().joinToString(",") { it.name.take(3) }) + if (found.rest) " rest" else ""
                AlarmForm.ASK_TIME in found.text -> "time"
                "24 hours" in found.text -> "far"
                else -> "clock"
            }
            val ok = got == want && (name == null || name.equals(found?.card?.label, ignoreCase = true)); if (ok) right++
            println("${if (ok) "OK  " else "MISS"} %.0fs $message -> $got (want $want) label=${found?.card?.label}".format((System.nanoTime() - t) / 1e9))
        }
        println("ALARMS_DONE $right of ${lines.size}"); engine.close(); System.exit(0)
    }
}
