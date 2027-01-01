package dev.noteschat.core

import java.time.LocalDateTime

class FakeAgenda : EditableAgenda {
    val map = linkedMapOf<Long, Entry>()
    var broken = false
    override var open = true
    private var next = 11L

    fun seed(title: String, start: String, minutes: Long = 60, own: Boolean = true, repeats: Boolean = false, calendar: String = Entry.NAME): Entry {
        val at = LocalDateTime.parse(start)
        return Entry(next++, title, at, at.plusMinutes(minutes), calendar = calendar, own = own, repeats = repeats).also { map[it.id] = it }
    }

    override fun between(from: LocalDateTime, to: LocalDateTime) = map.values.filter { it.start < to && it.end > from || it.start == from }.sortedBy { it.start }
    override fun get(id: Long) = map[id]
    override fun add(entry: Entry): Entry? = if (broken || !open) null else entry.copy(id = next++).also { map[it.id] = it }
    override fun takeBack(entry: Entry) { map.remove(entry.id) }
    override fun change(before: Entry, after: Entry): Boolean {
        if (broken || map[before.id]?.sameAs(before) != true) return false
        map[before.id] = after
        return true
    }
    override fun remove(before: Entry): Boolean = !broken && map[before.id]?.sameAs(before) == true && map.remove(before.id) != null
}

class FakeLinks : EventLinks {
    val map = linkedMapOf<Long, EventLink>()
    override fun all() = map.values.toList()
    override fun put(link: EventLink) { map[link.event] = link }
    override fun remove(event: Long) { map.remove(event) }
}
