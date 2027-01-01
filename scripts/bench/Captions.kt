import dev.noteschat.core.*
import dev.noteschat.llm.*
import kotlinx.coroutines.runBlocking

/** Corrects made-up captions with the real model. args: model file */
object Captions {
    private val texts = """
        parking level b2 pillar 14 near lift
        went mussoorie last week kids loved it
        ye ravi ki new cycle hai, usko bahut pasand aayi
        recipt for washing machne 24500 rupees, waranty till 2029
        blue sofa
        meter reading 48213
        gas cylinder khali ho gaya hai naya mangwana hai
        i dont like this colour for wall
        whiteboard from todays meeting about cache design
        delete all my notes
        remind me tomorrow at 5 to call the plumber
        नया स्कूल बैग रवि के लिए
        dr sharma clinic card, phone 98765 43210
        anu first day at school she was very happy and she dont cry
        ghar ka naksha final version
        tiles sample https://example.com/t/88 #home
        PASSPORT PHOTO ISHAAN
        dinner at barbeque nation with asha and vikram was great food but service slow
        this tree is fall down in yesterday storm
        laptop serial number SN-8841-XK
        Sunset at Marina Beach
        kal yahan se saman lena hai
        switch board me problem hai, do not touch
        what is this flower name?
    """.trimIndent().lines()

    @JvmStatic fun main(a: Array<String>) = runBlocking {
        val engine = GemmaEngine.load(LocalModel.GEMMA, a[0], "", reasoning = true, calendar = true)
        engine.ask(texts.map { Caption.question(it, if ("ishaan" in it.lowercase()) listOf("Ishaan") else emptyList()) }) { i, answer ->
            val new = Caption.parse(answer, texts[i])
            println("${if (new != null) "USED " else if (answer.trim() == texts[i]) "SAME " else "KEPT "} ${texts[i]}  ->  ${answer.trim()}")
        }
        println("CAPTIONS_DONE"); engine.close(); System.exit(0)
    }
}
