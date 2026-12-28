package dev.noteschat.llm

import android.os.SystemClock
import com.google.ai.edge.litertlm.ActivationDataType
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.LiteRtLmJniException
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingMode
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import dev.noteschat.core.Log
import dev.noteschat.core.Asker
import dev.noteschat.core.ChatModel
import dev.noteschat.core.Decider
import dev.noteschat.core.Decision
import dev.noteschat.core.ModelReply
import dev.noteschat.core.Names
import dev.noteschat.core.Prompt
import dev.noteschat.core.Room
import dev.noteschat.core.Speech
import dev.noteschat.core.ToolRequest
import dev.noteschat.core.ToolResult
import dev.noteschat.core.ToolSpecs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.buffer

/** The models that can answer. Each needs its own file, and the user chooses one. The names are saved in the settings. */
enum class LocalModel(
    val title: String,
    val room: Room,
    internal val contextTokens: Int,
    /** Tokens of chat after which a fresh conversation starts. */
    internal val rolloverTokens: Int,
    internal val answerTokens: Int,
    /** The most tokens the model may think before it handles a message, if reasoning is on. */
    internal val thoughtTokens: Int,

    /** The same after a tool. With none, Gemma thinks aloud in its answer. With some, Bolt calls the tool again. */
    internal val afterToolTokens: Int,
    internal val questionsAtOnce: Int,
    /** Whether it also writes down speech. */
    val hears: Boolean,
    internal val hasDrafter: Boolean,
) {
    GEMMA("Gemma 4 E4B", Room.FULL, 4096, 1000, 768, 400, 160, 5, hears = true, hasDrafter = true),

    /**
     * NVIDIA's further training of Gemma 4 E4B, as published for LiteRT-LM: 2048 tokens of context, no audio
     * encoder and no drafter. Every message starts afresh, with the last few messages as text.
     */
    BOLT("Nemotron 3.5 Bolt E4B", Room.SMALL, 2048, 0, 400, 150, 1, 2, hears = false, hasDrafter = false),
}

/**
 * Gemma 4 E4B on the Galaxy S23 Ultra's Adreno 740 GPU.
 *
 * What makes it fast:
 * - GPU backend. No NPU build of this model is published for the Snapdragon 8 Gen 2 (SM8550).
 * - Speculative decoding with the model's built-in drafter. With the default lenience of 0 it does
 *   not change what the model would say.
 * - The system prompt and tool definitions are processed once, in [base], and again only when the user
 *   changes their instructions. Every fresh
 *   conversation is a clone of it.
 * - Each message first gets a one-word decision about its kind. That happens in the same conversation,
 *   so the message is processed once. A second conversation for it would cost more: the runtime (0.21.0)
 *   does not give back about 45 MB of each one, measured on a CPU.
 * - A 4096-token context, enough for a turn, keeps the key-value cache small.
 * - Speech goes to the same model, so there is no second one to download or keep in memory. The
 *   runtime loads the audio encoder, which runs on the CPU, when it is first needed.
 * - Thinking, if it is on, is limited and kept out of the decision. After a tool
 *   there is less of it, because with none at all the model thinks aloud in its answer. Constrained decoding keeps tool calls well formed, so none are retried.
 *
 * Not thread safe, except [stop].
 */
@OptIn(ExperimentalApi::class)
class GemmaEngine private constructor(
    private val engine: Engine,
    val which: LocalModel,
    private var base: Conversation?,
    private var instructions: String,
    private var reasoning: Boolean,
    private var calendar: Boolean = false,
) : ChatModel, Decider, Asker {

    @Volatile private var conversation: Conversation? = null

    /** Conversations started so far. The runtime does not give back all of their memory. */
    var conversations = 0
        private set
    private var toolRan = false
    private var recap: List<String> = emptyList()
    private var recentChat: List<String> = emptyList()

    /** The message being answered, with its context. */
    private var shown = ""
    @Volatile private var stopped = false
    @Volatile private var reader: Conversation? = null

    /** Seconds from sending until the first output, and for the whole turn. */
    var firstOutputSeconds = 0.0
        private set
    var turnSeconds = 0.0
        private set
    var decisionSeconds = 0.0
        private set
    private var startedAt = 0L
    private var sawOutput = false

    /** Processes the system prompt again if the user's instructions have changed. Ends the running conversation. */
    fun prepare(currentInstructions: String, reason: Boolean = reasoning, withCalendar: Boolean = calendar) {
        if (base != null && currentInstructions == instructions && reason == reasoning && withCalendar == calendar) return
        // The old conversations are closed first, so that two sets of caches never exist at once.
        reset()
        base?.let { runCatching { it.close() } }
        base = null
        instructions = currentInstructions
        reasoning = reason
        calendar = withCalendar
        base = engine.createConversation(conversationConfig(currentInstructions, which, reasoning, calendar))
    }

    /** Call before each user message. [recentChat] is used only if a fresh conversation is needed. */
    fun beginTurn(recentChat: List<String>, currentInstructions: String, withCalendar: Boolean = false) {
        stopped = false
        toolRan = false
        startedAt = SystemClock.elapsedRealtime()
        sawOutput = false
        this.recentChat = recentChat
        prepare(currentInstructions, withCalendar = withCalendar)
        val start = checkNotNull(base)
        val current = conversation
        if (current != null && current.getTokenCount() > start.getTokenCount() + (if (calendar) which.rolloverTokens / 3 else which.rolloverTokens)) reset()
        if (conversation == null) {
            recap = recentChat
            conversations++
            conversation = try {
                start.clone()
            } catch (e: LiteRtLmJniException) {
                Log.w(TAG, "Could not clone, so the system prompt is processed again", e)
                engine.createConversation(conversationConfig(instructions, which, reasoning, calendar))
            }
        }
    }

    override suspend fun decide(message: String): String {
        val earlier = recap
        recap = emptyList()
        shown = message
        val word = startingOverOnce({ userMessage("$message\n\n${Decision.ASK}", earlier) }, { userMessage("$message\n\n${Decision.ASK}", recentChat) }) { send(it, {}, DECISION_TOKENS).text }
        decisionSeconds = secondsSinceStart()
        sawOutput = false
        Log.d(TAG, "decision=$word after $decisionSeconds s")
        return word
    }

    /** Answers the message given to [decide]. */
    override suspend fun sendUser(text: String, onText: (String) -> Unit): ModelReply =
        startingOverOnce({ Message.user(text) }, afterReset = { userMessage("$shown\n\n$text", recentChat) }) { send(it, onText, thoughts = which.thoughtTokens) }

    /** No tool has run yet at either step, so if the runtime fails it is safe to try again with everything fresh. */
    private suspend fun <T> startingOverOnce(
        message: () -> Message, afterReset: () -> Message = message, run: suspend (Message) -> T,
    ): T = try {
        run(message())
    } catch (e: LiteRtLmJniException) {
        // A new conversation would not know what the tools have done, and could do it again.
        if (toolRan) throw e
        Log.w(TAG, "The model failed, so the conversation is rebuilt", e)
        base?.let { runCatching { it.close() } }
        base = null
        prepare(instructions)
        conversation = checkNotNull(base).clone()
        run(afterReset())
    }

    private fun userMessage(text: String, earlier: List<String>): Message = Message.user(
        if (earlier.isEmpty()) text
        else "Earlier in this chat, for context:\n${earlier.joinToString("\n")}\n\n$text",
    )

    override suspend fun sendToolResults(results: List<ToolResult>, onText: (String) -> Unit): ModelReply {
        toolRan = true
        return send(Message.tool(Contents.of(results.map { Content.ToolResponse(it.name, it.result) })), onText, thoughts = which.afterToolTokens)
    }

    /**
     * A decision is only cut off by [limit]. The runtime's own responseFormat could restrict it to the
     * allowed words, but in 0.21.0 that restriction then stays on for the answer as well.
     */
    private suspend fun send(message: Message, onText: (String) -> Unit, limit: Int = which.answerTokens, thoughts: Int = 0): ModelReply {
        if (stopped) throw CancellationException("Stopped")
        val current = checkNotNull(conversation) { "beginTurn was not called" }
        val text = StringBuilder()
        val calls = mutableListOf<ToolRequest>()
        var finish: String? = null
        // The runtime drops chunks when the flow's buffer is full, so the buffer must be unlimited.
        // In 0.21.0 a single message can't switch thinking off again, and 0 is ignored, but a limit of 1 token works.
        val budget = if (reasoning) thoughts.coerceAtLeast(1) else 0
        val thought = StringBuilder()
        current.sendMessageStream(message, maxOutputToken = limit + budget, thinkingConfig = ThinkingConfig(enableThinking = reasoning, thinkingTokenBudget = budget))
            .buffer(Channel.UNLIMITED)
            .collect { chunk ->
                if (!sawOutput) {
                    sawOutput = true
                    firstOutputSeconds = secondsSinceStart()
                }
                chunk.channels["thought"]?.let(thought::append)
                chunk.toolCalls.forEach { calls += ToolRequest(it.name, it.arguments) }
                val piece = chunk.toString().replace(END_OF_THOUGHT, "") // Left over when a thought was cut off.
                if (piece.isNotEmpty()) {
                    text.append(piece)
                    onText(text.toString())
                }
                if (chunk.finishReason != null) {
                    finish = chunk.finishReason
                    Log.d(TAG, "finish=$finish tokens=${current.getTokenCount()} stats=${chunk.executorStats}")
                }
            }
        if (thought.isNotEmpty()) Log.d(TAG, "thought=${thought.toString().replace("\n", " / ")}")
        turnSeconds = secondsSinceStart()
        if (finish == "max_tokens" && limit == which.answerTokens) throw IllegalStateException("That was too much for one message. Try a smaller step.")
        return ModelReply(text.toString(), calls)
    }

    /** Writes down recorded speech. It uses a conversation of its own, so it can't start any tool. */
    suspend fun transcribe(sound: ShortArray, names: List<String> = emptyList()): String {
        stopped = false
        return Speech.parts(sound).map { part ->
            if (stopped) throw CancellationException("Stopped")
            val text = StringBuilder()
            engine.createConversation(
                ConversationConfig(
                    samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                    thinkingConfig = ThinkingConfig(enableThinking = false),
                ),
            ).use { listener ->
                val message = Message.user(
                    Contents.of(listOf(Content.Text(Prompt.TRANSCRIBE + Names.hint(names)), Content.AudioBytes(Speech.wav(sound, part)))),
                )
                listener.sendMessageStream(message, maxOutputToken = MAX_SPEECH_TOKENS)
                    .buffer(Channel.UNLIMITED)
                    .collect { text.append(it.toString()) }
            }
            Names.fix(Speech.words(text.toString()), names)
        }.filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** Writes down the text in a photo. It uses a conversation of its own, so what the photo says can't start any tool. */
    suspend fun read(jpeg: ByteArray): String {
        stopped = false
        conversations++
        val since = SystemClock.elapsedRealtime()
        val text = StringBuilder()
        engine.createConversation(
            ConversationConfig(
                samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                thinkingConfig = ThinkingConfig(enableThinking = false),
            ),
        ).use { side ->
            reader = side
            try {
                side.sendMessageStream(Message.user(Contents.of(listOf(Content.ImageBytes(jpeg), Content.Text(Prompt.READ_PHOTO)))), maxOutputToken = MAX_PHOTO_TOKENS)
                    .buffer(Channel.UNLIMITED)
                    .collect { text.append(it.toString()) }
            } finally {
                reader = null
            }
            Log.i(TAG, "photo read in ${(SystemClock.elapsedRealtime() - since) / 1000.0} s, ${side.getTokenCount()} tokens")
        }
        if (stopped) throw CancellationException("Stopped")
        return Prompt.readFromPhoto(text.toString().replace(END_OF_THOUGHT, ""))
    }

    /** Asks questions that have nothing to do with the chat or with each other, without any tools. */
    suspend fun ask(questions: List<String>, onAnswer: (Int, String) -> Unit) {
        stopped = false
        // The runtime does not give back all memory of a conversation, so several questions share one.
        questions.withIndex().chunked(which.questionsAtOnce).forEach { some ->
            engine.createConversation(
                ConversationConfig(
                    samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                    thinkingConfig = ThinkingConfig(enableThinking = false),
                ),
            ).use { asker ->
                for ((i, question) in some) {
                    if (stopped) throw CancellationException("Stopped")
                    val text = StringBuilder()
                    asker.sendMessageStream(Message.user(question), maxOutputToken = MAX_ANSWER_TOKENS)
                        .buffer(Channel.UNLIMITED)
                        .collect { text.append(it.toString()) }
                    onAnswer(i, text.toString())
                }
            }
        }
    }

    /** Always short, so the digits come out right whatever the length of the chat. */
    override suspend fun <T> interview(intro: String, questions: suspend (suspend (String) -> String) -> T): T {
        val since = SystemClock.elapsedRealtime()
        conversations++
        return engine.createConversation(
            ConversationConfig(
                samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                thinkingConfig = ThinkingConfig(enableThinking = false),
            ),
        ).use { side ->
            var first = intro
            questions { question ->
                if (stopped) throw CancellationException("Stopped")
                val text = StringBuilder()
                side.sendMessageStream(Message.user(first + question), maxOutputToken = OPTION_TOKENS).buffer(Channel.UNLIMITED).collect { text.append(it.toString()) }
                first = ""
                text.toString().replace(END_OF_THOUGHT, "").trim()
            }.also { Log.d(TAG, "interview took ${(SystemClock.elapsedRealtime() - since) / 1000.0} s, ${side.getTokenCount()} tokens") }
        }
    }

    /** Whether the GPU can really calculate with this precision. On some, the first answer fails. */
    private fun works(): Boolean = kotlinx.coroutines.runBlocking {
        interview("") { ask -> ask("Copy this number and write nothing else: 4827") }.also { Log.i(TAG, "test answer: $it") }.contains("4827")
    }

    /** Interrupts the running reply. The conversation must be [reset] afterwards. */
    fun stop() {
        stopped = true
        runCatching { conversation?.cancelProcess() }
        runCatching { reader?.cancelProcess() }
    }

    fun reset() {
        conversation?.let { runCatching { it.close() } }
        conversation = null
    }

    fun close() {
        reset()
        base?.let { runCatching { it.close() } }
        runCatching { engine.close() }
    }

    private fun secondsSinceStart() = (SystemClock.elapsedRealtime() - startedAt) / 1000.0

    private class Declared(private val json: String) : OpenApiTool {
        override fun getToolDescriptionJsonString() = json
        override fun execute(paramsJsonString: String): String = error("Tools are run by Agent, not by the runtime")
    }

    companion object {
        private const val TAG = "GemmaEngine"
        private const val END_OF_THOUGHT = "<channel|>"
        private const val MAX_SPEECH_TOKENS = 500
        private const val MAX_PHOTO_TOKENS = 1200
        private const val DECISION_TOKENS = 12
        private const val MAX_ANSWER_TOKENS = 200
        private const val OPTION_TOKENS = 12

        private fun conversationConfig(instructions: String, which: LocalModel, reasoning: Boolean, calendar: Boolean) = ConversationConfig(
            systemInstruction = Contents.of(Prompt.system(instructions, which.room, calendar)),
            tools = (if (which.room == Room.SMALL) ToolSpecs.short else if (calendar) ToolSpecs.all + ToolSpecs.calendar else ToolSpecs.all).map { tool(Declared(it)) },
            automaticToolCalling = false,
            samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.2),
            thinkingConfig = ThinkingConfig(enableThinking = reasoning, thinkingTokenBudget = if (reasoning) which.thoughtTokens else 0),
            prefillPrefaceOnInit = true,
        )

        /**
         * Takes several seconds, and longer the first time, when the GPU programs are compiled. With [forSpeech], only [transcribe] is made ready.
         * [precise] calculates with 32-bit numbers. With 16 bits, the digits in a chat of more than about 2,048 tokens
         * come out wrong on the GPU (LiteRT-LM issues 4001 and 4749), but 32 bits need about 1.7 GB more memory.
         */
        fun load(which: LocalModel, modelPath: String, instructions: String, reasoning: Boolean, forSpeech: Boolean = false, calendar: Boolean = false, precise: Boolean = false, photosOnCpu: Boolean = false): GemmaEngine {
            val engine = Engine(
                EngineConfig(
                    modelPath = modelPath,
                    backend = Backend.GPU(),
                    audioBackend = if (which.hears) Backend.CPU() else null,
                    // Like the part for speech, this one is only loaded when it is needed.
                    visionBackend = if (!which.hears) null else if (photosOnCpu) Backend.CPU() else Backend.GPU(),
                    maxNumTokens = which.contextTokens,
                    activationDataType = if (precise) ActivationDataType.FLOAT32 else null,
                    speculativeDecodingConfig = if (which.hasDrafter) SpeculativeDecodingConfig(SpeculativeDecodingMode.ADAPTIVE) else null,
                ),
            )
            try {
                engine.initialize()
                ExperimentalFlags.enableConversationConstrainedDecoding = true
                val base = if (forSpeech) null else engine.createConversation(conversationConfig(instructions, which, reasoning, calendar))
                return GemmaEngine(engine, which, base, instructions, reasoning, calendar).also {
                    try {
                        if (precise) check(it.works()) { "32-bit numbers do not work on this phone" }
                    } catch (e: Throwable) {
                        runCatching { base?.close() } // Before the engine that it belongs to.
                        throw e
                    }
                }
            } catch (e: Throwable) {
                if (engine.isInitialized()) runCatching { engine.close() }
                throw e
            }
        }
    }
}
