import dev.noteschat.core.*
import dev.noteschat.llm.*
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.LocalDateTime

/** Reads photos and saves their text with the real model. args: model file, folder with exp.txt (name|text, lines split by /) and the photos of the branch bench-photos */
object PhotoNotes {
    @JvmStatic fun main(a: Array<String>) = runBlocking {
        val engine = GemmaEngine.load(LocalModel.GEMMA, a[0], "", reasoning = true, calendar = true)
        var read = 0; var kept = 0; val lines = File(a[1], "exp.txt").readLines()
        for (l in lines) {
            val (name, want) = l.split("|"); val t = System.nanoTime()
            val got = engine.read(File(a[1], "$name.jpg").readBytes())
            fun plain(s: String) = s.lowercase().replace(Regex("[\\s/,.:]+"), "")
            val right = plain(got) == plain(want); if (right) read++
            println("${if (right) "OK  " else "MISS"} $name read in %.0fs [${got.replace("\n", "/")}]".format((System.nanoTime() - t) / 1e9))
            if (got.isEmpty()) { kept++; continue }
            val notes = FakeNotes().apply { seed("Shopping list", "coffee"); seed("Home", "wifi router model 45") }; val agenda = FakeAgenda()
            engine.beginTurn(emptyList(), "", true)
            val cards = mutableListOf<Card>()
            val answer = Agent(engine, notes, decider = { engine.decide(it); "save" }, asker = engine, agenda = agenda, links = FakeLinks())
                .run(got, LocalDateTime.of(2026, 12, 28, 13, 0), emptyList(), emptyList(), { "c" }, recording = "![[Photo 2026-12-28 130000.jpg]]", onCard = { cards += it }, onText = {})
            engine.reset()
            val note = notes.all().firstOrNull { "![[Photo" in it.body }
            val all = note != null && NoteSearch.tokens(note.body).toSet().containsAll(NoteSearch.tokens(got).filter { agenda.map.isEmpty() }) && Numbers.unknown(got.lines().filter { it.count(Char::isDigit) > 4 }.joinToString(" "), listOf(note.body)).isEmpty()
            if (all) kept++
            println("${if (all) "KEPT" else "LOST"} $name %.0fs -> ${note?.title}: ${note?.body?.replace("\n", " / ")} | ${agenda.map.values.joinToString { "${it.title} ${it.start}" }} | ${answer.replace("\n", " / ")}".format((System.nanoTime() - t) / 1e9))
        }
        println("PHOTOS_DONE read $read, kept $kept of ${lines.size}"); engine.close(); System.exit(0)
    }
}
