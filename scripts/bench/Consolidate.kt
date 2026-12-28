import dev.noteschat.core.*
import dev.noteschat.llm.*
import kotlinx.coroutines.runBlocking
import java.io.File

/** Finds notes that belong together with the real models. args: model file, embedding model, files with "letter|title|body", where notes of one letter belong together */
object Consolidate {
    @JvmStatic fun main(a: Array<String>) = runBlocking {
        val gemma = GemmaEngine.load(LocalModel.GEMMA, a[0], "", reasoning = false, calendar = false)
        val meaning = EgMeaning(a[1])
        for (file in a.drop(2)) {
            val notes = FakeNotes(); val letter = HashMap<Long, String>()
            for (l in File(file).readLines()) { val (g, t, b) = l.split("|"); letter[notes.seed(t, b.replace(";", "\n")).id] = g }
            val sets = Consolidation.candidates(Consolidation.eligible(notes.all()), meaning)
            val t = System.nanoTime()
            fun pairs(s: List<Note>) = s.indices.flatMap { i -> (i + 1 until s.size).map { j -> setOf(s[i].id, s[j].id) } }
            fun right(p: Set<Long>) = p.map { letter[it] }.toSet().size == 1
            fun count(found: List<List<Note>>) = found.flatMap(::pairs).toSet().let { "right ${it.count(::right)}, wrong ${it.count { p -> !right(p) }}" }
            val sure = mutableListOf<List<Note>>(); val all = mutableListOf<List<Note>>()
            gemma.ask(sets.map { Consolidation.question(it.notes) }) { i, answer ->
                val found = Consolidation.parse(answer, sets[i].notes); all += found; if (sets[i].sure) sure += found
                println("  %.2f %s %s -> %s   [%s]".format(sets[i].near, if (sets[i].sure) "sure" else "more", sets[i].notes.map { it.title }, found.map { it.title }, answer.trim().replace("\n", " / ").take(260)))
            }
            val wanted = notes.all().flatMap { x -> notes.all().filter { it.id > x.id && letter[it.id] == letter[x.id] } }.size
            println("RESULT $file: wanted $wanted. As before: ${count(Consolidation.combine(sure))}. Now: ${count(Consolidation.combine(all))}. ${sets.count { it.sure }} + ${sets.count { !it.sure }} sets, %.0f s".format((System.nanoTime() - t) / 1e9))
        }
        println("CONS_DONE"); gemma.close(); System.exit(0)
    }
}
