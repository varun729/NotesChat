package dev.noteschat.core

class FakeNotes : EditableNotes {
    val map = linkedMapOf<Long, Note>()
    var destructiveWrites = 0
    private var next = 1L
    private var clock = 1L

    fun seed(title: String, body: String) = create(title, body)

    override fun all() = map.values.sortedByDescending { it.updatedAt }
    override fun get(id: Long) = map[id]
    override fun create(title: String, body: String) =
        Note(next++, title, body, clock++).also { map[it.id] = it }

    override fun append(id: Long, text: String): Note? {
        val n = map[id] ?: return null
        return n.copy(body = if (n.body.isEmpty()) text else n.body + "\n" + text, updatedAt = clock++)
            .also { map[id] = it }
    }

    override fun replaceIfUnchanged(expected: Note, title: String, body: String): Boolean {
        val n = map[expected.id] ?: return false
        if (n.title != expected.title || n.body != expected.body) return false
        destructiveWrites++
        map[n.id] = n.copy(title = title, body = body, updatedAt = clock++)
        return true
    }

    private val trash = HashMap<String, Note>()
    override fun toTrash(expected: Note): String? = copyToTrash(expected).takeIf { deleteIfUnchanged(expected) }
    override fun copyToTrash(expected: Note): String? = map[expected.id]?.let { n -> "${trash.size}".also { trash[it] = n } }
    override fun inTrash(name: String) = name in trash
    override fun takeBack(id: Long, name: String, replace: Boolean): Boolean {
        if (id in map && !replace) return false
        map[id] = trash.remove(name) ?: return false
        return true
    }

    override fun deleteIfUnchanged(expected: Note): Boolean {
        val n = map[expected.id] ?: return false
        if (n.title != expected.title || n.body != expected.body) return false
        destructiveWrites++
        map.remove(n.id)
        return true
    }
}

/** Replays scripted replies and records what it was sent. */
class ScriptedModel(vararg replies: ModelReply) : ChatModel {
    private val queue = ArrayDeque(replies.toList())
    val prompts = mutableListOf<String>()
    val results = mutableListOf<ToolResult>()
    override suspend fun sendUser(text: String, onText: (String) -> Unit): ModelReply {
        prompts += text
        return next(onText)
    }
    override suspend fun sendToolResults(results: List<ToolResult>, onText: (String) -> Unit): ModelReply {
        this.results += results
        return next(onText)
    }
    private fun next(onText: (String) -> Unit) =
        (if (queue.size > 1) queue.removeFirst() else queue.first()).also { onText(it.text) }
}
