package dev.noteschat.core

/** One-line descriptions, used to tell the model what the user decided. */
fun Change.describe(): String = when (this) {
    is Change.ReplaceLine -> "change \"${old.text}\" to \"$new\" in note $noteId ($noteTitle)"
    is Change.DeleteLines -> "delete ${lines.joinToString { "\"${it.text}\"" }} from note $noteId ($noteTitle)"
    is Change.RenameNote -> "rename note $noteId from \"$noteTitle\" to \"$newTitle\""
    is Change.RewriteInstructions -> "replace the wording of all instructions"
    is Change.EventOnly -> "change the calendar entry \"$noteTitle\""
    is Change.DeleteNote -> "delete note $noteId ($noteTitle)"
}.let { if (it.length > 240) it.take(240) + "…" else it }
