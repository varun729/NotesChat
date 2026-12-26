import dev.noteschat.core.*
import dev.noteschat.llm.*
import kotlinx.coroutines.runBlocking
import java.io.File

/** Whole turns with a real model: message in, resulting cards and answer checked. args: model name, model file, meaning file, scenarios, first, count, "think" or "plain" */
object E2e {
    @JvmStatic fun main(a: Array<String>) = runBlocking {
        val which = LocalModel.valueOf(a[0])
        val engine = GemmaEngine.load(which, a[1], "", reasoning = a[6] == "think")
        val meaning = EgMeaning(a[2])
        val lines = File(a[3]).readLines()
        val base = lines.filter { it.startsWith("NOTE|") }.map { it.split("|") }
        val right = sortedMapOf<String, IntArray>(); val times = mutableListOf<Double>()
        for (l in lines.filter { it.startsWith("T|") }.drop(a[4].toInt()).take(a[5].toInt())) {
            val (_, cat, rules, rawMsg, want) = l.split("|", limit = 5)
            val msg = if (rawMsg == "LONG") (1..14).joinToString(" ") { "Point $it of the school meeting: bring form ${it * 37} and pay ${it * 110} rupees at counter $it." } else rawMsg
            val f = FakeNotes(); base.forEach { f.seed(it[1], it[2].replace(";", "\n")) }
            val notes = WithInstructions(f, object : InstructionStore { override var text = rules.replace(";", "\n") })
            val cards = mutableListOf<Card>(); var n = 0
            var kind = ""; val t = System.nanoTime()
            engine.reset()
            val answer = try {
                engine.beginTurn(emptyList(), rules.replace(";", "\n"))
                Agent(engine, notes, meaning, which.room, engine).run(msg, java.time.LocalDateTime.of(2026, 12, 25, 13, 0), emptyList(), emptyList(),
                    { "c${n++}" }, null, { kind = it.word }, { cards += it }, {})
            } catch (e: Exception) { "ERROR ${e.message?.take(150)}" }
            val s = (System.nanoTime() - t) / 1e9; times += s
            val ok = want.split(" OR ").any { alt -> check(alt.split(" & "), cards, answer, msg) }
            right.getOrPut(cat) { IntArray(2) }.let { it[1]++; if (ok) it[0]++ }
            println("${if (ok) "OK  " else "MISS"} %.0fs [$cat/$kind] ${msg.take(70)} -> ${cards.joinToString(" ; ") { show(it) }.take(260)} | ${answer.replace("\n", " / ").take(160)}".format(s))
        }
        println("PART $which ${right.values.sumOf { it[0] }} of ${right.values.sumOf { it[1] }}  " + right.entries.joinToString { "${it.key} ${it.value[0]}/${it.value[1]}" } + "  mean %.1f s, median %.1f s".format(times.average(), times.sorted()[times.size / 2]))
        engine.close(); System.exit(0)
    }

    fun show(c: Card) = when (c) {
        is Card.Added -> "ADD(${c.noteTitle}: ${c.text.replace("\n", "/")})"
        is Card.Proposal -> "ASK(${c.change.describe()})"
        is Card.Duplicate -> "DUP(${c.text})"
        is Card.Similar -> "SIM"
        else -> "?"
    }

    fun has(text: String, words: String) = words.split(",").all { Regex(it, RegexOption.IGNORE_CASE).containsMatchIn(text) }

    fun check(want: List<String>, all: List<Card>, answer: String, msg: String): Boolean {
        val cards = all.filter { it !is Card.Similar }.toMutableList()
        for (w in want) {
            val p = w.trim().split("~")
            fun take(test: (Card) -> Boolean): Boolean { val c = cards.filter(test); cards.removeAll(c); return c.isNotEmpty() }
            fun change(test: (Change) -> Boolean) = take { it is Card.Proposal && test(it.change) }
            val ok = when (p[0]) {
                "add" -> { // Items may also be added one by one.
                    val mine = cards.filterIsInstance<Card.Added>().filter { it.noteId != WithInstructions.ID && (p[1] == "*" || it.noteTitle == p[1]) && p[2].split(",").any { w2 -> has(it.text, w2) } }
                    cards.removeAll(mine); has(mine.joinToString("\n") { it.text }, p[2])
                }
                "long" -> take { it is Card.Added && (1..14).all { n -> "form ${n * 37} " in it.text && "${n * 110} rupees" in it.text } }
                "dup" -> take { it is Card.Duplicate && has(it.text, p[1]) }
                "rep" -> change { it is Change.ReplaceLine && has(it.old.text, p[1]) && has(it.new, p[2]) && !(p[2] != "" && has(it.new, p[1])) }
                "del" -> change { c -> c is Change.DeleteLines && c.lines.size == p.size - 1 && p.drop(1).all { w2 -> c.lines.any { has(it.text, w2) } } }
                "dels" -> p.drop(1).all { w2 -> cards.any { it is Card.Proposal && it.change is Change.DeleteLines && (it.change as Change.DeleteLines).lines.any { l -> has(l.text, w2) } } } && change { it is Change.DeleteLines && it.lines.all { l -> p.drop(1).any { w2 -> has(l.text, w2) } } }
                "delnote" -> change { it is Change.DeleteNote && it.noteTitle == p[1] }
                "ren" -> change { it is Change.RenameNote && it.noteTitle == p[1] && has(it.newTitle, p[2]) }
                "rule" -> take { it is Card.Added && it.noteId == WithInstructions.ID && has(it.text, p[1]) }
                "ans" -> has(answer, p[1])
                "chat" -> answer.isNotBlank() && !answer.startsWith("ERROR") && "couldn't work" !in answer
                else -> error(w)
            }
            if (!ok) return false
        }
        return cards.isEmpty()
    }
}
