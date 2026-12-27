package dev.noteschat.core

/**
 * What a message asks for. It is decided before the message is answered, by [Decider], and limits
 * what the answer may do: tools in [blocked] refuse to run. The limits are only about steering the
 * model. Changes and deletions need the user's confirmation whatever is decided here.
 */
enum class Kind(
    /** What the decision model writes. */
    val word: String,
    /** Told to the answering model with the message. */
    val guidance: String,
    /** Shown to the user while the answer is prepared. */
    val status: String,
    val blocked: Set<String> = emptySet(),
) {
    SAVE("save", "new information to save.", "Saving…", setOf("add_instruction", "rewrite_instructions", "delete_lines", "delete_note", "change_event", "cancel_event")),
    QUESTION("question", "a question. Answer it from the notes and save nothing.", "Looking in your notes…",
        setOf("create_note", "append_to_note", "add_instruction", "rewrite_instructions", "replace_line", "rename_note", "delete_lines", "delete_note",
            "save_event", "change_event", "cancel_event")),
    CHANGE("change", "a change to something already saved. If it also has something new, save that part. If no note has it, save it as new information.", "Finding what to change…"),
    DELETE("delete", "a request to remove something saved. If it also has something new, save that part.", "Finding what to delete…",
        setOf("add_instruction", "rewrite_instructions")),
    RULE("rule", "about your lasting instructions, in note 0. Save nothing in other notes.", "Updating your instructions…",
        setOf("create_note", "rename_note", "save_event", "change_event", "cancel_event")),
    CHAT("chat", "small talk. Just reply, and save nothing. If it answers your last question, do what was asked for instead.", "Thinking…"),

    /** More than one of these, or unclear. Nothing is blocked. */
    SEVERAL("several", "more than one request, or unclear. Handle each part.", "Working through your message…");

    companion object {
        /** The first kind named in the decision model's output. Anything unexpected leaves every tool available. */
        fun parse(output: String): Kind = find(output) ?: SEVERAL

        fun find(output: String): Kind? =
            Regex("[a-z]+").findAll(output.lowercase()).firstNotNullOfOrNull { found -> entries.find { it.word == found.value } }
    }
}

/** The first of the two steps for each message. */
fun interface Decider {
    /**
     * Shows the model the message with its context and returns the model's word for its kind. The
     * second step, [ChatModel.sendUser], continues from there, so the message is processed only once.
     */
    suspend fun decide(message: String): String
}

object Decision {
    const val ASK = "Step 1: which kind is this message? If it has two different requests, such as remove one thing and add " +
        "another, or a question and something to save, the kind is several. If it only answers your last question, it has the " +
        "kind of the request you asked about. Reply with one word: save, question, change, delete, rule, chat or several."

    /** The same question for a short conversation of its own, if the first answer was not one of the words. */
    fun alone(message: String) = """
        Which kind is this message? Answer with one word.
        Options: save (something new to write down, or to be reminded of), question, change (something already saved, or something done), delete, rule (how you should always work), chat, several (more than one of these).
        Message: "${message.take(1500)}"
    """.trimIndent()

    private val joined = Regex("(?i)\\b(and|also|plus|aur|bhi)\\b|और|भी")

    /** The model sometimes sees only the question in "when is it? also add milk", and then the milk would be lost. */
    fun kind(output: String, message: String): Kind =
        Kind.parse(output).let { if (it == Kind.QUESTION && joined.containsMatchIn(message)) Kind.SEVERAL else it }

    fun handle(kind: Kind) = "Step 2: this message is ${kind.guidance} Handle it now."
}
