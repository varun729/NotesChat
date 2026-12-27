package dev.noteschat.core

/** What happens in the app, for finding out what went wrong. The app writes it to files that only it can read. */
object Log {
    fun interface Sink {
        fun write(level: Char, tag: String, text: String, error: Throwable?)
    }

    /** Outside the app, as in the benchmark, it goes to the console. */
    @Volatile var sink = Sink { _, tag, text, error -> println("   [$tag] $text${error?.let { " ($it)" }.orEmpty()}") }

    fun d(tag: String, text: String) = write('D', tag, text, null)
    fun i(tag: String, text: String) = write('I', tag, text, null)
    fun w(tag: String, text: String, error: Throwable? = null) = write('W', tag, text, error)
    fun e(tag: String, text: String, error: Throwable? = null) = write('E', tag, text, error)

    /** Logging must never be the reason that something fails. */
    private fun write(level: Char, tag: String, text: String, error: Throwable?) {
        try {
            sink.write(level, tag, text, error)
        } catch (_: Exception) {
        }
    }
}
