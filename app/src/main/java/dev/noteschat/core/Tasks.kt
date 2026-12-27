package dev.noteschat.core

import java.security.MessageDigest

/**
 * Decides which part of the chat belongs to the message at hand. Once the notes have changed since the message before,
 * by the chat, by the user's answer to a card or in Obsidian, that task is over, and the next message starts a new one.
 */
class Tasks(private val load: () -> Pair<String, Long>, private val save: (stamp: String, from: Long) -> Unit) {

    /** Call once before each message is answered. Returns the number of the first message of its task: [message] itself if the task is new. */
    fun startOf(message: Long, notes: List<Note>, instructions: String): Long {
        val now = stamp(notes, instructions)
        val (before, from) = load()
        if (now == before) return from
        save(now, message)
        return message
    }

    private fun stamp(notes: List<Note>, instructions: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun add(text: String) = text.toByteArray().let { digest.update("${it.size}:".toByteArray()); digest.update(it) }
        add(instructions)
        notes.sortedBy { it.id }.forEach { add("${it.id}"); add(it.title); add(it.body) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
