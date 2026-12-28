import com.google.ai.edge.litertlm.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.*
import java.io.File
@OptIn(ExperimentalApi::class)
object Photos { @JvmStatic fun main(a: Array<String>) = runBlocking {
    val e = Engine(EngineConfig(modelPath = a[0], backend = Backend.CPU(threadCount = 2), visionBackend = Backend.CPU(threadCount = 2), maxNumTokens = 4096)); e.initialize()
    ExperimentalFlags.visualTokenBudget = a[2].toInt()
    val prompt = File(a[3]).readText().trim()
    for (l in File(a[1], "exp.txt").readLines()) { val (k, want) = l.split("|"); val t = System.nanoTime(); val s = StringBuilder()
        e.createConversation(ConversationConfig(samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0), thinkingConfig = ThinkingConfig(enableThinking = false))).use { c ->
            c.sendMessageStream(Message.user(Contents.of(listOf(Content.ImageBytes(File(a[1], "$k.jpg").readBytes()), Content.Text(prompt)))), maxOutputToken = 300).collect { s.append(it.toString()) }
            val got = s.toString().trim().replace("\n", "/"); fun n(x: String) = x.lowercase().replace(Regex("[\\s/,.:]+"), "")
            println("${if (n(got) == n(want)) "OK  " else "MISS"} $k %.0fs ${c.getTokenCount()}t want[$want] got[$got]".format((System.nanoTime() - t) / 1e9)) }
    }
    println("PHOTOS_DONE ${a[2]} rss=" + File("/proc/self/status").readLines().first { it.startsWith("VmHWM") }); e.close(); System.exit(0)
} }
