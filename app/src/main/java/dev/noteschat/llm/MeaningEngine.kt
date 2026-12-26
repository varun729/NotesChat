package dev.noteschat.llm

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData
import dev.noteschat.core.Meaning
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * EmbeddingGemma 2 (270M, text) on the CPU, so that it never waits for Gemma on the GPU. Each line of the notes
 * becomes a vector once. Comparing is a scan over all of them, which takes milliseconds for thousands of lines.
 */
class MeaningEngine(modelPath: String, private val store: VectorStore) : Meaning, AutoCloseable {
    private val engine = EmbeddingEngine(EmbeddingEngineConfig(modelPath = modelPath, backend = Backend.CPU(threadCount = 4)))
        .also { it.initialize() }
    private var closed = false

    /** Makes vectors for [lines] that have none, and forgets those of lines that are gone. */
    fun index(lines: List<String>, goOn: () -> Boolean) {
        val wanted = lines.toSet()
        store.keepOnly(wanted)
        for (line in wanted) {
            if (!goOn()) return
            if (line !in store) store[line] = vector(line) ?: return
        }
    }

    override fun scores(text: String, lines: List<String>): DoubleArray {
        val query = store[text] ?: vector(text)
        return DoubleArray(lines.size) { i ->
            val line = store[lines[i]]
            if (query == null || line == null) Double.NaN else dot(query, line)
        }
    }

    override fun compare(texts: List<String>, goOn: () -> Boolean): List<DoubleArray> {
        val all = texts.map { if (goOn()) vector(it) else null }
        return all.map { a -> DoubleArray(all.size) { i -> all[i]?.let { b -> a?.let { dot(it, b) } } ?: 0.0 } }
    }

    // One text at a time, so that a message never waits for a whole vault to be indexed.
    @Synchronized
    private fun vector(text: String): FloatArray? = if (closed) null else engine.computeEmbedding(
        listOf(InputData.Text("task: sentence similarity | query: $text")),
        EmbeddingOptions(normalize = true, insertSpecialTokens = true, outputSize = SIZE),
    ).embedding

    @Synchronized
    override fun close() {
        if (!closed) engine.close()
        closed = true
    }

    private fun dot(a: FloatArray, b: FloatArray): Double {
        var sum = 0f
        for (i in a.indices) sum += a[i] * b[i]
        return sum.toDouble()
    }

    companion object {
        const val SIZE = 768
    }
}

/** Vectors by the hash of their text, so no text of a vault is copied here. It can be rebuilt at any time. */
class VectorStore(context: Context) : SQLiteOpenHelper(context, "meaning.db", null, 1) {
    private val vectors = java.util.concurrent.ConcurrentHashMap<String, FloatArray>()

    init {
        readableDatabase.rawQuery("SELECT key, vector FROM vectors", null).use { c ->
            while (c.moveToNext()) {
                val bytes = ByteBuffer.wrap(c.getBlob(1)).asFloatBuffer()
                vectors[c.getString(0)] = FloatArray(bytes.remaining()).also(bytes::get)
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) = db.execSQL("CREATE TABLE vectors (key TEXT PRIMARY KEY, vector BLOB NOT NULL)")
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    operator fun get(text: String): FloatArray? = vectors[key(text)]
    operator fun contains(text: String) = vectors.containsKey(key(text))
    operator fun set(text: String, vector: FloatArray) {
        val key = key(text)
        vectors[key] = vector
        val bytes = ByteBuffer.allocate(vector.size * 4).apply { asFloatBuffer().put(vector) }.array()
        writableDatabase.execSQL("INSERT OR REPLACE INTO vectors VALUES (?, ?)", arrayOf(key, bytes))
    }

    fun keepOnly(texts: Set<String>) {
        val keys = texts.mapTo(HashSet(), ::key)
        vectors.keys.filter { it !in keys }.forEach {
            vectors.remove(it)
            writableDatabase.execSQL("DELETE FROM vectors WHERE key = ?", arrayOf(it))
        }
    }

    private fun key(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
