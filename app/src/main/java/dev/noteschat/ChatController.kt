package dev.noteschat

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.AlarmClock
import dev.noteschat.core.Agent
import dev.noteschat.core.AlarmAnswer
import dev.noteschat.core.AlarmForm
import dev.noteschat.core.Caption
import dev.noteschat.core.NoteSearch
import dev.noteschat.core.Card
import dev.noteschat.core.Change
import dev.noteschat.core.ChangeApplier
import dev.noteschat.core.Confirmation
import dev.noteschat.core.Consolidation
import dev.noteschat.core.Drift
import dev.noteschat.core.EditableNotes
import dev.noteschat.core.Waiting
import dev.noteschat.core.Entry
import dev.noteschat.core.EventLine
import dev.noteschat.core.InstructionStore
import dev.noteschat.core.Kind
import dev.noteschat.core.Log
import dev.noteschat.core.Names
import dev.noteschat.core.Note
import dev.noteschat.core.ProposalStatus
import dev.noteschat.core.Created
import dev.noteschat.core.CropBox
import dev.noteschat.core.Decider
import dev.noteschat.core.PenStroke
import dev.noteschat.core.PhotoStamp
import dev.noteschat.core.Recordings
import dev.noteschat.core.Similar
import dev.noteschat.core.Speech
import dev.noteschat.core.VaultNotes
import dev.noteschat.core.WithInstructions
import dev.noteschat.core.describe
import dev.noteschat.data.Backup
import dev.noteschat.data.ChatMessage
import dev.noteschat.data.canUndo
import dev.noteschat.data.contextOf
import dev.noteschat.data.startsTask
import dev.noteschat.data.NotesDb
import dev.noteschat.data.PhoneCalendar
import dev.noteschat.data.Updates
import dev.noteschat.llm.GemmaEngine
import dev.noteschat.llm.LocalModel
import dev.noteschat.llm.MeaningEngine
import dev.noteschat.llm.ModelFile
import dev.noteschat.llm.Player
import dev.noteschat.llm.Recorder
import dev.noteschat.llm.VectorStore
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface ModelState {
    data object Checking : ModelState
    data class Missing(val error: String? = null) : ModelState
    data class Downloading(val bytes: Long, val note: String?) : ModelState

    /** [first] is the first load on this phone, which prepares the model for its GPU and takes longer. [usual] is how many seconds the last one took. */
    data class Loading(val first: Boolean, val usual: Int = 0) : ModelState
    data object Ready : ModelState
    data class Failed(val error: String) : ModelState
}

/** Waits until the model is in memory. False if the user has [stopped] the wait or the model can't be loaded. */
internal suspend fun waitForModel(model: StateFlow<ModelState>, stopped: StateFlow<Boolean>): Boolean =
    combine(model, stopped) { now, stop ->
        when {
            stop || now is ModelState.Failed || now is ModelState.Missing -> false
            now is ModelState.Ready -> true
            else -> null
        }
    }.filterNotNull().first()

sealed interface VoiceState {
    data object Idle : VoiceState
    /** [mayKeep] is false when a recording is already waiting to be sent. */
    data class Listening(val seconds: Int, val mayKeep: Boolean = true) : VoiceState
    data object Writing : VoiceState

    /** Gemma reads the text in a photo. */
    data object Reading : VoiceState
}

/** Whether things with a day or time go in the phone's calendar too. */
sealed interface CalendarState {
    data object Off : CalendarState
    data object NotAllowed : CalendarState

    /** The user has not made the calendar yet, or it has not reached the phone. */
    data object Missing : CalendarState
    /** Without [shown], it is switched off in the calendar app and gives no alerts. */
    data class Ready(val account: String, val shown: Boolean = true) : CalendarState

    /** Whether entries can go in. */
    val open get() = this is Ready && shown
}

/** Holds the app's state for as long as the process lives. */
class ChatController(private val context: Context, private val appLogs: AppLogs = AppLogs(context)) {
    /** One failed task must not end the app. The user sees that nothing happened, and the log says why. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.e(TAG, "A task failed", e) })
    val updates = Updates(context, scope)
    private val db = NotesDb(context)
    private val settings = context.getSharedPreferences("notes", Context.MODE_PRIVATE).also {
        // Nothing is stored only if the app was never used. After an update, the tutorial stays in the menu.
        if (TUTORIAL_OPEN !in it) it.edit().putBoolean(TUTORIAL_OPEN, it.all.isEmpty()).commit()
    }
    private val _tutorial = MutableStateFlow(settings.getBoolean(TUTORIAL_OPEN, false))

    /** Whether the tutorial is still to be shown on first use. */
    val tutorial: StateFlow<Boolean> = _tutorial.asStateFlow()

    fun tutorialSeen() {
        settings.edit().putBoolean(TUTORIAL_OPEN, false).commit()
        _tutorial.value = false
    }

    private val instructionFile = context.getSharedPreferences("instructions", Context.MODE_PRIVATE)
    private val _names = MutableStateFlow(instructionFile.getString(NAMES, "").orEmpty())
    val names: StateFlow<String> = _names.asStateFlow()
    private val _instructions = MutableStateFlow(instructionFile.getString(INSTRUCTIONS, "").orEmpty())

    /** The user's standing instructions, one per line. They are added to the model's system prompt. */
    val instructions: StateFlow<String> = _instructions.asStateFlow()
    private val instructionStore = object : InstructionStore {
        override var text: String
            get() = _instructions.value
            set(value) {
                instructionFile.edit().putString(INSTRUCTIONS, value).commit()
                _instructions.value = value
            }
    }
    private val _vault = MutableStateFlow(settings.getString(VAULT, null))

    /** The path of the Obsidian vault in use, or null when the notes are kept inside this app. */
    val vault: StateFlow<String?> = _vault.asStateFlow()
    private val _leftNotes = MutableStateFlow(0)
    private val _vaultOpen = MutableStateFlow(canOpenVault())

    /** False if a vault is chosen but can't be read right now. Notes are then not kept elsewhere. */
    val vaultOpen: StateFlow<Boolean> = _vaultOpen.asStateFlow()

    /** How many notes are still in the app although a vault is chosen now. */
    val leftNotes: StateFlow<Int> = _leftNotes.asStateFlow()
    @Volatile private var store: EditableNotes = openStore()
    @Volatile private var recordings: Recordings = openRecordings()
    private val modelFiles = LocalModel.entries.associateWith { ModelFile.of(it, context) }
    private val _which = MutableStateFlow(savedModel())

    /** The model that answers. */
    val which: StateFlow<LocalModel> = _which.asStateFlow()
    private val modelFile get() = modelFiles.getValue(_which.value)
    private var gaveUpPrecise = false
    private val _precise = MutableStateFlow(savedPrecise())

    /** Whether Gemma calculates with 32-bit numbers, which keeps digits right in longer chats. */
    val precise: StateFlow<Boolean> = _precise.asStateFlow()

    private val _reasoning = MutableStateFlow(settings.getBoolean(REASONING, true))

    /** Whether the model thinks before it handles a message. */
    val reasoning: StateFlow<Boolean> = _reasoning.asStateFlow()
    private val _modelNotice = MutableStateFlow<String?>(null)
    val modelNotice: StateFlow<String?> = _modelNotice.asStateFlow()
    private val phoneCalendar = PhoneCalendar(context)
    private val _calendar = MutableStateFlow<CalendarState>(CalendarState.Off)
    val calendar: StateFlow<CalendarState> = _calendar.asStateFlow()
    private val _offerCalendar = MutableStateFlow(settings.getBoolean(OFFER_CALENDAR, true))
    val offerCalendar: StateFlow<Boolean> = _offerCalendar.asStateFlow()
    private val meaningFile = ModelFile.meaning(context)
    val modelSize get() = modelFile.size
    val meaningSize get() = meaningFile.size
    @Volatile private var meaning: MeaningEngine? = null
    private val vectors by lazy { VectorStore(context) }
    private var meaningJob: Job? = null
    private val indexLock = Mutex()

    /** Held while the engine is loading, answering or closing. */
    private val engineLock = Mutex()
    @Volatile private var engine: GemmaEngine? = null

    /** Gemma while it writes down speech for a model that can't hear. */
    @Volatile private var listener: GemmaEngine? = null
    private var modelJob: Job? = null
    @Volatile private var foreground = false

    /** Decisions the model has not heard about yet. */
    private val events = mutableListOf<String>()

    private val _model = MutableStateFlow<ModelState>(ModelState.Checking)
    val model: StateFlow<ModelState> = _model.asStateFlow()
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()
    private val _notes = MutableStateFlow<List<Note>>(emptyList())
    val notes: StateFlow<List<Note>> = _notes.asStateFlow()
    private val stopping = MutableStateFlow(false)
    private var stopRequested by stopping::value
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _meaningState = MutableStateFlow<ModelState>(ModelState.Checking)

    /** The small model that finds lines with a similar meaning. The app works without it. */
    val meaningState: StateFlow<ModelState> = _meaningState.asStateFlow()
    private val _offerMeaning = MutableStateFlow(settings.getBoolean(OFFER_MEANING, true))
    val offerMeaning: StateFlow<Boolean> = _offerMeaning.asStateFlow()
    private val _kind = MutableStateFlow<Kind?>(null)

    /** What the message being answered was understood as. Null until that is decided. */
    val kind: StateFlow<Kind?> = _kind.asStateFlow()
    private val _speed = MutableStateFlow<String?>(null)
    val speed: StateFlow<String?> = _speed.asStateFlow()

    private val recorder = Recorder(context)
    private val discarding = MutableStateFlow(false)
    private var discardSpeech by discarding::value
    private val _voice = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val voice: StateFlow<VoiceState> = _voice.asStateFlow()
    private val _transcript = MutableStateFlow<String?>(null)

    /** Recognised speech, waiting to be put in the input box. It is never sent from here. */
    val transcript: StateFlow<String?> = _transcript.asStateFlow()
    private val _voiceProblem = MutableStateFlow<String?>(null)
    val voiceProblem: StateFlow<String?> = _voiceProblem.asStateFlow()
    private val _keepRecording = MutableStateFlow(settings.getBoolean(KEEP, false))

    /** Whether the sound is kept with the note. Such a recording is limited to 30 seconds. */
    val keepRecording: StateFlow<Boolean> = _keepRecording.asStateFlow()
    private val unsentFolder = File(context.filesDir, "unsent")
    private val _recording = MutableStateFlow(unsentFolder.listFiles()?.firstOrNull())

    /** A recording that goes with the next message. It is a file, so it outlives the app being closed. */
    val recording: StateFlow<File?> = _recording.asStateFlow()

    /** Whether the photo that waits is kept as it is, without reading it. */
    private val _photoNote = MutableStateFlow(settings.getBoolean(PHOTO_NOTE, false))
    val photoNote: StateFlow<Boolean> = _photoNote.asStateFlow()
    private fun setPhotoNote(on: Boolean) {
        _photoNote.value = on
        settings.edit().putBoolean(PHOTO_NOTE, on).commit()
    }
    val player = Player(context)
    private val _useEarlier = MutableStateFlow(settings.getBoolean(EARLIER, false))

    /** Whether the model sees the messages before the next one. If not, each message is a task of its own. */
    val useEarlier: StateFlow<Boolean> = _useEarlier.asStateFlow()

    fun useEarlierMessages(on: Boolean) {
        settings.edit().putBoolean(EARLIER, on).commit()
        _useEarlier.value = on
    }

    private val _draft = MutableStateFlow(settings.getString(DRAFT, "").orEmpty())

    /** The text in the input box. It stays when the user goes to another screen or the app is closed. */
    val draft: StateFlow<String> = _draft.asStateFlow()

    fun write(text: String) {
        _draft.value = text
        settings.edit().putString(DRAFT, text).apply()
    }

    val hasLowMemory: Boolean = ActivityManager.MemoryInfo().let { info ->
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
        info.totalMem < 10_000_000_000
    }

    /** New messages wait for this. Otherwise one could be stored first, and then appear twice. */
    private val historyLoaded = scope.launch {
        synchronized(_messages) {
            _messages.value = db.messages(300)
            _messages.value.lastOrNull()?.let(::finishInterrupted)
        }
    }

    /** Android can end the app in the middle of a reply. Without a word about it, the user would think that the message was handled. */
    private fun finishInterrupted(last: ChatMessage) {
        val started = !last.fromUser && (last.text.isEmpty() || last.text == READING)
        if (!last.fromUser && !started) return
        val asked = _messages.value.lastOrNull { it.fromUser }?.text.orEmpty()
        val said = "The app was closed before this was finished. " + when {
            last.cards.isNotEmpty() -> "What it had done by then is shown here."
            _draft.value.isNotEmpty() || asked.isEmpty() || asked == ONLY_SOUND || asked == ONLY_PHOTO -> "Please send the message again."
            else -> "Your message is in the input box again, so that you can send it once more.".also { write(asked) }
        }
        if (started) edit(last.id) { it.copy(text = said) } else add(db.insertMessage(false, said))
    }

    init {
        if (settings.getBoolean(TRYING, false)) {
            settings.edit().remove(TRYING).putString(MODEL, LocalModel.GEMMA.name).commit()
            _modelNotice.value = "The app closed while ${LocalModel.BOLT.title} was working, so it is back to ${LocalModel.GEMMA.title}."
        }
        if (settings.getBoolean(TRYING_PHOTO, false)) { // The app ended while it read one.
            val onCpu = photosOnCpu || appLogs.mayHaveRunOutOfMemory()
            Log.w(TAG, "The app ended while it read a photo. On the CPU from now on: $onCpu")
            settings.edit().remove(TRYING_PHOTO).putBoolean(PHOTOS_ON_CPU, onCpu).commit()
        }
        if (gaveUpPrecise && _modelNotice.value == null) _modelNotice.value = NOT_PRECISE
        scope.launch { countLeft() }
        scope.launch { fileRecording() }
        checkCalendar()
        scope.launch {
            _model.collect { model -> ModelService.tell(context) { it.copy(loading = model is ModelState.Loading, ready = model is ModelState.Ready) } }
        }
        // Version 0.9 kept old texts here. Undoing now works from the vault's trash.
        File(context.filesDir, "undo").deleteRecursively()
        // Gets the changed system prompt ready while the user reads, instead of at the next message.
        scope.launch {
            combine(_instructions, _reasoning, _calendar) { text, reason, _ -> text to reason }.drop(1).collectLatest { (text, reason) ->
                engineLock.withLock {
                    try {
                        engine?.prepare(text, reason, usesCalendar)
                    } catch (e: Exception) {
                        Log.w(TAG, "The instructions will be prepared with the next message", e)
                    }
                }
            }
        }
    }

    // Model

    /** Whether to ask now if the app may show its notification. True only once. */
    fun asksToNotify(): Boolean = !settings.getBoolean(ASKED_TO_NOTIFY, false).also { settings.edit().putBoolean(ASKED_TO_NOTIFY, true).apply() }

    /** Gives back the memory of the model, from the notification. The model is loaded again when the app is opened. */
    fun freeMemory() {
        if (foreground || !_busy.compareAndSet(false, true)) return
        scope.launch {
            try {
                engineLock.withLock {
                    Log.i(TAG, "The user frees the memory of the model")
                    engine?.close()
                    engine = null
                    _model.value = ModelState.Checking
                }
            } finally {
                _busy.value = false
            }
            loadMissing() // If the app was opened in the meantime.
        }
    }

    @Synchronized
    fun onForeground() {
        foreground = true
        ModelService.tell(context) { it.copy(open = true) }
        scope.launch {
            _calendar.value = calendarNow()
            if (!settings.getBoolean(CALENDAR_ASKED, false)) if (_calendar.value.open || noCalendar) calendarAsked() else _askCalendar.value = true
            tellCalendarChanges()
        }
        scope.launch { refreshNotes() } // The vault may have been edited in Obsidian.
        loadMissing()
    }

    /** For tests, where there is no model. */
    @androidx.annotation.VisibleForTesting
    internal fun pretend(state: ModelState) {
        _model.value = state
    }

    /** Nothing is loaded in the background, where the user would not see what the memory is used for, unless a message waits for it. */
    private val mayLoad get() = foreground || _busy.value

    /**
     * Does [work] as soon as the model is in memory, so that the user never has to wait before writing or speaking.
     * If it can't be loaded, or the user stops the wait, [otherwise] is done.
     */
    private suspend fun <T> withModel(stopped: StateFlow<Boolean>, otherwise: suspend () -> T, work: suspend (GemmaEngine) -> T): T {
        if (engine == null) Log.i(TAG, "Waiting for the model")
        if (_model.value is ModelState.Checking) loadMissing()
        while (waitForModel(_model, stopped)) {
            engineLock.withLock { engine?.let { return work(it) } }
            delay(50) // It was just taken out of memory to be loaded anew.
        }
        return otherwise()
    }

    @Synchronized
    private fun loadMissing() {
        if (!mayLoad) return
        if (engine == null && modelJob?.isActive != true) modelJob = scope.launch { prepareModel() }
        if (meaning == null && meaningJob?.isActive != true) meaningJob = scope.launch { prepareMeaning() }
    }

    /** The model stays in memory, so that the app is ready when the user comes back. If Android needs the memory, it closes the app. */
    @Synchronized
    fun onBackground() {
        foreground = false
        ModelService.tell(context) { it.copy(open = false) }
        trying(false) // From here on, the app being closed says nothing about the model.
        settings.edit().remove(TRYING_PRECISE).commit()
        recorder.stop()
        player.stop()
    }

    @Synchronized
    fun download(allowMobileData: Boolean) {
        if (modelJob?.isActive == true) return
        downloadMeaning(allowMobileData)
        modelJob = scope.launch {
            try {
                modelFile.start(allowMobileData)
            } catch (e: Exception) {
                _model.value = ModelState.Missing(e.message)
                return@launch
            }
            prepareModel()
        }
    }

    @Synchronized
    fun cancelDownload() {
        modelJob?.cancel()
        modelJob = scope.launch {
            modelFile.cancel()
            _model.value = ModelState.Missing()
        }
        if (_meaningState.value is ModelState.Downloading) {
            meaningJob?.cancel()
            meaningJob = scope.launch {
                meaningFile.cancel()
                _meaningState.value = ModelState.Missing()
            }
        }
    }

    @Synchronized
    fun downloadMeaning(allowMobileData: Boolean) {
        if (meaning != null || _meaningState.value is ModelState.Downloading) return
        meaningJob?.cancel()
        meaningJob = scope.launch {
            try {
                if (!meaningFile.isReady) meaningFile.start(allowMobileData)
            } catch (e: Exception) {
                _meaningState.value = ModelState.Missing(e.message)
                return@launch
            }
            prepareMeaning()
        }
    }

    fun declineMeaning() {
        settings.edit().putBoolean(OFFER_MEANING, false).apply()
        _offerMeaning.value = false
    }

    private suspend fun prepareMeaning() {
        while (true) {
            val status = try {
                meaningFile.poll()
            } catch (e: IllegalStateException) {
                ModelFile.Status.Failed(e.message ?: "Phone storage is not available")
            }
            when (status) {
                ModelFile.Status.Done -> break
                ModelFile.Status.None -> return _meaningState.emit(ModelState.Missing())
                is ModelFile.Status.Failed -> return _meaningState.emit(ModelState.Missing(status.message))
                is ModelFile.Status.Running -> _meaningState.value = ModelState.Downloading(status.bytes, status.note)
            }
            delay(1000)
        }
        _meaningState.value = try {
            meaning = MeaningEngine(meaningFile.file.path, vectors)
            ModelState.Ready
        } catch (e: Throwable) {
            Log.e(TAG, "Similar meanings are not available", e)
            ModelState.Failed(e.message ?: "Unknown error")
        }
        index()
    }

    /** Brings the vectors up to date with the notes, in the background. */
    private fun index() {
        val current = meaning ?: return
        scope.launch {
            indexLock.withLock {
                try {
                    current.index(Similar.lines(store.all()).map { it.text }) { meaning === current }
                } catch (e: Exception) {
                    Log.w(TAG, "The notes were not indexed", e)
                }
            }
        }
    }

    private suspend fun prepareModel() {
        while (true) {
            val status = try {
                modelFile.poll()
            } catch (e: IllegalStateException) {
                ModelFile.Status.Failed(e.message ?: "Phone storage is not available")
            }
            when (status) {
                ModelFile.Status.Done -> break
                ModelFile.Status.None -> return _model.emit(ModelState.Missing())
                is ModelFile.Status.Failed -> return _model.emit(ModelState.Missing(status.message))
                is ModelFile.Status.Running -> _model.value = ModelState.Downloading(status.bytes, status.note)
            }
            delay(1000)
        }
        synchronized(this) {
            if (!mayLoad) { // The download has finished in the background. It is loaded when the user comes back.
                modelJob = null
                _model.value = ModelState.Checking
                return
            }
        }
        engineLock.withLock {
            if (engine != null) return
            val key = "${_which.value} ${_precise.value}"
            val since = SystemClock.elapsedRealtime()
            _model.value = ModelState.Loading(first = key !in settings.getStringSet(LOADED, emptySet()).orEmpty(), usual = settings.getInt(LOAD_SECONDS, 0))
            _model.value = try {
                trying(foreground)
                engine = loadModel()
                trying(false)
                val seconds = ((SystemClock.elapsedRealtime() - since) / 1000).toInt()
                Log.i(TAG, "Loaded ${_which.value}, calendar $usesCalendar, in $seconds s")
                settings.edit().putInt(LOAD_SECONDS, seconds).putStringSet(LOADED, settings.getStringSet(LOADED, emptySet()).orEmpty() + "${_which.value} ${_precise.value}").apply()
                ModelState.Ready
            } catch (e: Throwable) { // Includes a missing native library.
                Log.e(TAG, "Model did not load", e)
                trying(false)
                ModelState.Failed(e.message ?: "Unknown error")
            }
        }
    }

    /** Photos are read on the GPU, unless that has failed on this phone. */
    private val photosOnCpu get() = settings.getBoolean(PHOTOS_ON_CPU, false)

    private fun loadModel(): GemmaEngine = try {
        loadPrecisely()
    } catch (e: Throwable) {
        if (photosOnCpu || !_which.value.hears) throw e
        Log.e(TAG, "The model did not load. Next try: photos on the CPU", e)
        settings.edit().putBoolean(PHOTOS_ON_CPU, true).commit()
        try {
            loadPrecisely()
        } catch (again: Throwable) {
            settings.edit().remove(PHOTOS_ON_CPU).commit() // That was not the reason.
            throw again
        }
    }

    /** Gemma first tries 32-bit numbers. If that fails, or the app ended while it tried, it goes on with 16 bits. */
    private fun loadPrecisely(): GemmaEngine {
        fun load(precise: Boolean) =
            GemmaEngine.load(_which.value, modelFile.file.path, _instructions.value, _reasoning.value, calendar = usesCalendar, precise = precise, photosOnCpu = photosOnCpu)
        if (_which.value != LocalModel.GEMMA || !_precise.value) return load(false)
        try {
            settings.edit().putBoolean(TRYING_PRECISE, foreground).commit()
            return load(true).also { Log.i(TAG, "Gemma calculates with 32-bit numbers") }
        } catch (e: Throwable) { // Also a lack of memory.
            Log.e(TAG, "32-bit numbers do not work", e)
            // If this fails as well, the numbers were not the reason, and the setting stays.
            return load(false).also {
                settings.edit().putBoolean(PRECISE, false).commit()
                _precise.value = false
                _modelNotice.value = NOT_PRECISE
            }
        } finally {
            settings.edit().remove(TRYING_PRECISE).commit()
        }
    }

    private fun savedPrecise(): Boolean {
        // The app ended while it tried, most likely for lack of memory.
        if (settings.getBoolean(TRYING_PRECISE, false)) {
            settings.edit().remove(TRYING_PRECISE).commit()
            gaveUpPrecise = appLogs.mayHaveRunOutOfMemory()
            Log.w(TAG, "The app ended while it used 32-bit numbers. Because of them: $gaveUpPrecise")
            if (gaveUpPrecise) settings.edit().putBoolean(PRECISE, false).commit()
        }
        return settings.getBoolean(PRECISE, true)
    }

    fun usePrecise(on: Boolean) {
        if (on == _precise.value || !_busy.compareAndSet(false, true)) return
        val before = modelJob
        scope.launch {
            try {
                before?.cancelAndJoin()
                engineLock.withLock {
                    engine?.close()
                    engine = null
                    settings.edit().putBoolean(PRECISE, on).commit()
                    _precise.value = on
                    _model.value = ModelState.Checking
                }
            } finally {
                _busy.value = false
            }
            loadMissing()
        }
    }

    /** If the app crashes while this is set, it starts with Gemma again, so that it can't get stuck in crashes. */
    private fun trying(on: Boolean) {
        if (_which.value != LocalModel.GEMMA && settings.getBoolean(TRYING, false) != on) settings.edit().putBoolean(TRYING, on).commit()
    }

    private fun savedModel(): LocalModel =
        if (settings.getBoolean(TRYING, false)) LocalModel.GEMMA
        else LocalModel.entries.find { it.name == settings.getString(MODEL, null) } ?: LocalModel.GEMMA

    fun sizeOf(model: LocalModel) = modelFiles.getValue(model).size

    fun isDownloaded(model: LocalModel) = runCatching { modelFiles.getValue(model).isReady }.getOrDefault(false)

    /** Answers with [model] from now on. If it is not on the phone yet, the download screen comes next. */
    fun useModel(model: LocalModel) {
        if (model == _which.value || !_busy.compareAndSet(false, true)) return
        val before = modelJob
        scope.launch {
            try {
                before?.cancelAndJoin()
                engineLock.withLock {
                    engine?.close()
                    engine = null
                    settings.edit().putString(MODEL, model.name).remove(TRYING).commit()
                    _which.value = model
                    _model.value = ModelState.Checking
                    _modelNotice.value = null
                    _speed.value = null
                }
            } finally {
                _busy.value = false
            }
            loadMissing()
        }
    }

    fun useReasoning(on: Boolean) {
        settings.edit().putBoolean(REASONING, on).commit()
        _reasoning.value = on
    }

    /** Frees the storage of a model that is not in use. It can be downloaded again. */
    fun deleteModel(model: LocalModel) {
        if (model != _which.value) scope.launch { runCatching { modelFiles.getValue(model).delete() } }
    }

    fun dismissModelNotice() {
        _modelNotice.value = null
    }

    // Calendar

    private fun calendarNow(): CalendarState = when {
        !settings.getBoolean(CALENDAR, false) -> CalendarState.Off
        !phoneCalendar.allowed -> CalendarState.NotAllowed
        else -> try {
            phoneCalendar.own()?.let { CalendarState.Ready(it.account, it.shown) } ?: CalendarState.Missing
        } catch (e: RuntimeException) {
            Log.w(TAG, "The calendar can't be read", e)
            CalendarState.Missing
        }
    }

    /** Also while the calendar is not open yet, because then the entries wait for it. Bolt has no room for the extra tools. */
    private val usesCalendar get() = (_calendar.value is CalendarState.Ready || !noCalendar) && _which.value == LocalModel.GEMMA

    /** The user has said that no calendar should be used. */
    private val noCalendar get() = settings.getBoolean(NO_CALENDAR, false)
    private val _askCalendar = MutableStateFlow(false)

    /** Whether to ask the user now to open the calendar. */
    val askCalendar: StateFlow<Boolean> = _askCalendar.asStateFlow()

    fun calendarAsked() {
        settings.edit().putBoolean(CALENDAR_ASKED, true).commit()
        _askCalendar.value = false
    }

    /** Looks for the calendar again, and has Android fetch it in case the user has just made it. */
    fun lookForCalendar() {
        phoneCalendar.sync()
        checkCalendar()
    }

    /** The user may have made or removed the calendar, or changed the permission, in another app. */
    private val _logs = MutableStateFlow("")

    /** One line about the logs, for the user. */
    val logs: StateFlow<String> = _logs.asStateFlow()

    fun checkLogs() {
        scope.launch { _logs.value = "Now: ${sizeOfLogs()}." }
    }

    private fun sizeOfLogs() = "%.1f MB".format(appLogs.size / 1_000_000.0)

    fun saveLogs(uri: android.net.Uri) {
        scope.launch {
            _logs.value = "Saving…"
            _logs.value = try {
                checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use(appLogs::save)
                "Saved a copy."
            } catch (e: Exception) {
                Log.e(TAG, "The logs were not saved", e)
                "The copy was not saved: ${e.message}"
            }
        }
    }

    fun deleteLogs() {
        scope.launch {
            appLogs.delete()
            _logs.value = "Deleted."
        }
    }

    // Backup

    private val _backupState = MutableStateFlow("")
    val backupState: StateFlow<String> = _backupState.asStateFlow()
    private val _foundBackup = MutableStateFlow<Backup?>(null)

    /** What a chosen file holds. Nothing is restored before the user agrees. */
    val foundBackup: StateFlow<Backup?> = _foundBackup.asStateFlow()

    fun startBackup() {
        if (_foundBackup.value == null) _backupState.value = ""
    }

    fun saveBackup(uri: Uri) {
        scope.launch {
            _backupState.value = "Saving\u2026"
            _backupState.value = try {
                val backup = Backup(_instructions.value, _names.value, _reasoning.value, _keepRecording.value, _useEarlier.value, java.time.LocalDate.now().format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)))
                checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(backup.encode().toByteArray()) }
                // Read again, because this file may be all that is left of the old phone.
                check(readBackup(uri) == backup) { "The file is not complete" }
                "Saved and checked. Copy the file to your new phone."
            } catch (e: Exception) {
                Log.e(TAG, "The backup was not saved", e)
                "The backup was not saved: ${e.message}"
            }
        }
    }

    private fun readBackup(uri: Uri): Backup? =
        checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readNBytes(Backup.MAX_BYTES) }.let { Backup.decode(String(it)) }

    fun openBackup(uri: Uri) {
        scope.launch {
            _backupState.value = ""
            try {
                _foundBackup.value = readBackup(uri)
                if (_foundBackup.value == null) _backupState.value = "This is not a backup of Notes Chat. Its name starts with \"NotesChat-backup\"."
            } catch (e: Exception) {
                Log.e(TAG, "The backup was not opened", e)
                _backupState.value = "The file could not be opened: ${e.message}"
            }
        }
    }

    fun dropBackup() {
        _foundBackup.value = null
    }

    /** Call only after the user confirmed it. Adds what is missing and takes nothing away. */
    fun restoreBackup() {
        val backup = _foundBackup.value ?: return
        _foundBackup.value = null
        val left = synchronized(instructionStore) {
            val (all, left) = Backup.addRules(instructionStore.text, backup.instructions)
            if (all != instructionStore.text) instructionStore.text = all
            left
        }
        saveNames(_names.value + "\n" + backup.names)
        if (_reasoning.value != backup.reasoning) useReasoning(backup.reasoning)
        keepRecording(backup.keepRecording)
        useEarlierMessages(backup.useEarlier)
        _backupState.value = "Restored." + when (left) {
            0 -> ""
            1 -> " 1 instruction had no room and was left out."
            else -> " $left instructions had no room and were left out."
        } + if (_vault.value == null) " Next, choose your vault in Settings and connect your calendar in the menu." else ""
    }

    private val _backgroundHint = MutableStateFlow(Phone.isXiaomi && settings.getBoolean(BACKGROUND_HINT, true))

    /** Whether to show how to keep this phone from closing the app. */
    val backgroundHint: StateFlow<Boolean> = _backgroundHint.asStateFlow()

    fun dismissBackgroundHint() {
        settings.edit().putBoolean(BACKGROUND_HINT, false).apply()
        _backgroundHint.value = false
    }

    fun checkCalendar() {
        scope.launch { _calendar.value = calendarNow() }
    }

    fun useCalendar(on: Boolean) {
        settings.edit().putBoolean(CALENDAR, on).putBoolean(NO_CALENDAR, !on).putBoolean(OFFER_CALENDAR, false).commit()
        _offerCalendar.value = false
        checkCalendar()
    }

    fun declineCalendar() {
        settings.edit().putBoolean(OFFER_CALENDAR, false).apply()
        _offerCalendar.value = false
    }

    private fun applier() = ChangeApplier(store, phoneCalendar.takeIf { it.allowed }, db.links)

    /** Notes whose entry was changed in a calendar app come up as suggestions under the answer. */
    private fun suggestAfterCalendarChanges(messageId: Long, pending: List<Change>) {
        val found = calendarChanges(pending)
        if (found.isNotEmpty()) edit(messageId) { it.copy(cards = it.cards + found) }
    }

    /** The same when the app comes to the front, as a message of its own. */
    private suspend fun tellCalendarChanges() {
        if (!usesCalendar || _calendar.value !is CalendarState.Ready) return
        historyLoaded.join() // Or a suggestion that is already waiting would come twice.
        engineLock.withLock {
            val pending = _messages.value.flatMap { it.cards }.filterIsInstance<Card.Proposal>()
                .filter { it.status == ProposalStatus.PENDING }.map { it.change }
            // Another question now would make it unclear what a typed "yes" is for. This one can wait.
            if (pending.isNotEmpty()) return
            val found = calendarChanges(pending)
            if (found.isEmpty()) return
            val message = db.insertMessage(false, CALENDAR_CHANGED)
            add(message)
            edit(message.id) { it.copy(cards = found) }
        }
    }

    private fun calendarChanges(pending: List<Change>): List<Card> = try {
        Drift.find(phoneCalendar, db.links, store, LocalDateTime.now(), pending)
            .map { (change, reason) -> Card.Proposal(UUID.randomUUID().toString(), change, reason = reason) }
    } catch (e: Exception) {
        Log.w(TAG, "Notes and calendar were not compared", e)
        emptyList()
    }

    // Speech

    /** Records and writes down speech. The result only goes to the input box, where the user checks and sends it. */
    fun listen() {
        if (!_which.value.hears && !isDownloaded(LocalModel.GEMMA)) {
            _voiceProblem.value = "${_which.value.title} can't hear. Speech needs ${LocalModel.GEMMA.title}, which is not on this phone. Choose it in Settings, under Model, to download it."
            return
        }
        if (_model.value is ModelState.Failed || !_busy.compareAndSet(false, true)) return
        discardSpeech = false
        ModelService.tell(context) { it.copy(working = true) }
        player.stop()
        _voiceProblem.value = null
        val mayKeep = _recording.value == null // One message carries one recording.
        _voice.value = VoiceState.Listening(0, mayKeep)
        recorder.prepare()
        scope.launch {
            try {
                val sound = recorder.record(
                    limit = { if (mayKeep && _keepRecording.value) Recordings.MAX_SECONDS else Speech.MAX_SECONDS },
                    onSecond = { _voice.value = VoiceState.Listening(it, mayKeep) },
                )
                if (discardSpeech) return@launch
                // Kept before the words are recognised, so that it is safe whatever happens next.
                val mayStore = mayKeep && sound.size <= (Recordings.MAX_SECONDS + 1) * Speech.RATE
                fun store() {
                    unsentFolder.mkdirs()
                    val file = File(unsentFolder, Recordings.fileName(LocalDateTime.now()))
                    file.writeBytes(Speech.wav(sound, sound.indices))
                    _recording.value = file
                }
                val kept = mayStore && _keepRecording.value
                if (kept) store()
                _voice.value = VoiceState.Writing
                val text = if (Speech.isSilent(sound)) "" else withModel(discarding, otherwise = {
                    if (!discardSpeech) {
                        if (mayStore && !kept) store() // Or what was said would be lost.
                        throw IllegalStateException("the model is not loaded" + if (mayStore) ". The recording stays here" else "")
                    }
                    ""
                }) { byGemma { it.transcribe(sound, knownNames()) } }
                if (discardSpeech) return@launch // A recording already stored stays, until the user removes it.
                if (text.isEmpty()) _voiceProblem.value =
                    if (kept) "No speech was heard, but you can still save the recording." else "No speech was heard. Try again closer to the phone."
                else _transcript.value = text
            } catch (_: CancellationException) {
                // The user cancelled. A recording already stored stays.
            } catch (e: Exception) {
                Log.e(TAG, "Speech failed", e)
                _voiceProblem.value = "The speech could not be written down: ${e.message}"
            } finally {
                ModelService.tell(context) { it.copy(working = false) }
                _voice.value = VoiceState.Idle
                _busy.value = false
            }
        }
    }

    /** If the model in use can't hear or see, Gemma takes its place in memory for this, because both do not fit. */
    private suspend fun byGemma(work: suspend (GemmaEngine) -> String): String {
        val current = engine ?: throw IllegalStateException("The model isn't loaded")
        if (current.which.hears) return work(current)
        engine = null
        current.close()
        try {
            val gemma = GemmaEngine.load(LocalModel.GEMMA, modelFiles.getValue(LocalModel.GEMMA).file.path, "", reasoning = false, forSpeech = true, photosOnCpu = photosOnCpu)
            listener = gemma
            return if (discardSpeech) "" else work(gemma)
        } finally {
            listener?.close()
            listener = null
            withContext(NonCancellable) {
                try {
                    engine = loadModel()
                } catch (e: Throwable) {
                    Log.e(TAG, "Model did not load again", e)
                    _model.value = ModelState.Failed(e.message ?: "Unknown error")
                }
            }
        }
    }

    fun finishListening() = recorder.stop()

    /** Stops listening or writing down. Never deletes a recording that is already stored. */
    fun cancelListening() {
        discardSpeech = true
        recorder.stop()
        listener?.stop()
        engine?.stop()
    }

    fun transcriptTaken() {
        _transcript.value = null
    }

    fun keepRecording(keep: Boolean) {
        settings.edit().putBoolean(KEEP, keep).apply()
        _keepRecording.value = keep
    }

    // Photos

    /** Where the camera app puts its photo. */
    val cameraFile = File(context.cacheDir, "camera/photo.jpg")

    /** A photo that the user is cropping, and what was drawn on it. */
    class Cropping(val photo: Bitmap, val fromCamera: Boolean, val taken: LocalDateTime, val drawn: List<PenStroke> = emptyList())

    private val _cropping = MutableStateFlow<Cropping?>(null)
    val cropping: StateFlow<Cropping?> = _cropping.asStateFlow()

    /** Opens a photo for cropping. Nothing is read or saved before the user has chosen the part. */
    fun openPhoto(uri: Uri, fromCamera: Boolean = false) {
        _voiceProblem.value = null
        if (_recording.value != null) {
            _voiceProblem.value = "One message can carry one photo or recording. Please send or remove the one below first."
            return
        }
        scope.launch {
            try {
                // This also turns a photo that was taken with the phone on its side.
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("The file is not there")
                val photo = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > OPEN_SIZE) decoder.setTargetSize((info.size.width.toLong() * OPEN_SIZE / longest).toInt().coerceAtLeast(1), (info.size.height.toLong() * OPEN_SIZE / longest).toInt().coerceAtLeast(1))
                }
                _cropping.value = Cropping(photo, fromCamera, takenAt(bytes) ?: LocalDateTime.now())
            } catch (e: Exception) {
                Log.e(TAG, "The photo was not opened", e)
                _voiceProblem.value = "This photo could not be opened: ${e.message}"
            } finally {
                if (fromCamera) cameraFile.delete()
            }
        }
    }

    /** When the camera says that it took the photo. */
    private fun takenAt(photo: ByteArray): LocalDateTime? = try {
        android.media.ExifInterface(photo.inputStream()).getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL)
            ?.let { LocalDateTime.parse(it.trim(), DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")) }
    } catch (_: Exception) { // Such as a screenshot.
        null
    }

    fun noCamera() {
        _voiceProblem.value = "No camera app was found."
    }

    fun turnPhoto() {
        val old = _cropping.value ?: return
        val turn = Matrix().apply { postRotate(90f) }
        _cropping.value = Cropping(Bitmap.createBitmap(old.photo, 0, 0, old.photo.width, old.photo.height, turn, true), old.fromCamera, old.taken, old.drawn.map { it.turned() })
    }

    fun drawOnPhoto(stroke: PenStroke) = redraw { it + stroke }

    fun undoDrawing() = redraw { it.dropLast(1) }

    private fun redraw(change: (List<PenStroke>) -> List<PenStroke>) = _cropping.update { it?.run { Cropping(photo, fromCamera, taken, change(drawn)) } }

    /** A copy of [part] with the lines on it. It is what [box] holds of the photo. */
    private fun List<PenStroke>.drawnOn(part: Bitmap, box: CropBox): Bitmap {
        if (isEmpty()) return part
        val copy = checkNotNull(part.copy(Bitmap.Config.ARGB_8888, true)) { "Not enough memory" }
        val canvas = android.graphics.Canvas(copy)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = PenStroke.WIDTH * maxOf(copy.width, copy.height)
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
        }
        for (stroke in map { it.within(box) }) {
            paint.color = stroke.color.argb
            val path = android.graphics.Path()
            stroke.points.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x * copy.width, p.y * copy.height) else path.lineTo(p.x * copy.width, p.y * copy.height) }
            stroke.points.singleOrNull()?.let { path.lineTo(it.x * copy.width + 0.1f, it.y * copy.height) }
            canvas.drawPath(path, paint)
        }
        return copy
    }

    fun cancelCrop() {
        _cropping.value = null
    }

    /** Keeps this part of the photo for the next message. Its text is only read if the user wants that. Else it is a photo note. */
    fun usePhoto(box: CropBox, readText: Boolean = true) {
        val chosen = _cropping.value ?: return
        _cropping.value = null
        scope.launch {
            try {
                val photo = chosen.photo
                val (x, y, w, h) = box.pixels(photo.width, photo.height)
                val part = chosen.drawn.drawnOn(Bitmap.createBitmap(photo, x, y, w, h), box)
                val scale = minOf(1f, KEEP_SIZE.toFloat() / maxOf(w, h))
                val small = if (scale == 1f) part else Bitmap.createScaledBitmap(part, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), true)
                unsentFolder.mkdirs()
                val file = File(unsentFolder, Recordings.photoName(LocalDateTime.now()))
                // Written anew, so the place where it was taken is not in the file.
                file.outputStream().use { check(small.compress(Bitmap.CompressFormat.JPEG, 90, it)) { "The photo could not be stored" } }
                file.setLastModified(chosen.taken.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()) // For reading it later.
                setPhotoNote(!readText)
                _recording.value = file
            } catch (e: Exception) {
                Log.e(TAG, "The photo was not stored", e)
                _voiceProblem.value = "The photo could not be stored: ${e.message}"
                return@launch
            }
            if (readText) read()
        }
    }

    /** Reads the text in the photo that waits for the next message. */
    fun readPhoto() {
        scope.launch { read() }
    }

    /** The text only goes to the input box, where the user checks and sends it. */
    private suspend fun read() {
        val photo = _recording.value?.takeIf { Recordings.isPhoto(it.name) } ?: return
        if (!_which.value.hears && !isDownloaded(LocalModel.GEMMA)) {
            _voiceProblem.value = "${_which.value.title} can't read photos. That needs ${LocalModel.GEMMA.title}, which is not on this phone. You can still write the text yourself."
            return
        }
        _voiceProblem.value = null
        setPhotoNote(false)
        while (!_busy.compareAndSet(false, true)) _busy.first { !it }
        discardSpeech = false
        ModelService.tell(context) { it.copy(working = true) }
        _voice.value = VoiceState.Reading
        try {
            if (_recording.value != photo) return
            val jpeg = photo.readBytes()
            val taken = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(photo.lastModified()), java.time.ZoneId.systemDefault())
            // While the camera was open, Android may have freed the memory of the model.
            val text = withModel(discarding, otherwise = { null }) {
                settings.edit().putBoolean(TRYING_PHOTO, true).putBoolean(TRYING_PRECISE, foreground && _which.value == LocalModel.GEMMA && _precise.value).commit()
                try {
                    byGemma { it.read(jpeg) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (photosOnCpu) throw e
                    Log.e(TAG, "The photo was not read on the GPU. Next try: the CPU", e)
                    settings.edit().putBoolean(PHOTOS_ON_CPU, true).commit()
                    engine?.close()
                    engine = null
                    engine = loadModel()
                    byGemma { it.read(jpeg) }
                } finally {
                    settings.edit().remove(TRYING_PHOTO).remove(TRYING_PRECISE).commit()
                }
            }?.let { read ->
                PhotoStamp.remove(read, taken).also { if (it.length < read.length) Log.i(TAG, "Left out what the camera printed on the photo") }
            }
            if (discardSpeech || _recording.value != photo) return
            if (text == null) _voiceProblem.value = "The model isn't loaded, so the photo was not read. It stays here."
            else if (text.isEmpty()) _voiceProblem.value = "No text was found in the photo. You can write something about it, or save only the photo."
            else _transcript.value = text
        } catch (_: CancellationException) {
            // The user cancelled. The photo stays.
        } catch (e: Throwable) {
            Log.e(TAG, "The photo was not read", e)
            if (engine == null) _model.value = ModelState.Failed(e.message ?: "Unknown error")
            _voiceProblem.value = "The photo could not be read: ${e.message}. It stays here, and you can write the text yourself."
        } finally {
            ModelService.tell(context) { it.copy(working = false) }
            _voice.value = VoiceState.Idle
            _busy.value = false
        }
    }

    /** Deletes the recording or photo that has not been sent yet. Call only after the user confirmed it. */
    fun removeRecording() {
        player.stop()
        _recording.value?.delete()
        _recording.value = null
        setPhotoNote(false)
    }

    fun findRecording(name: String): File? = recordings.find(name)

    fun microphoneRefused() {
        _voiceProblem.value = "To speak notes, allow the microphone for Notes Chat in Android's settings."
    }

    // Chat

    fun send(input: String) = send(input, _recording.value)

    /** Asks the model for a new wording. It only takes effect once the user confirms it. */
    fun reorganiseInstructions() = send("Reorganise my rules into one coherent paragraph. Keep every rule.", null)

    private fun send(input: String, sound: File?) {
        val text = input.trim()
        if ((text.isEmpty() && sound == null) || !checkVault() || !_busy.compareAndSet(false, true)) return
        stopRequested = false
        _voiceProblem.value = null
        ModelService.tell(context) { it.copy(working = true) }
        player.stop()
        scope.launch {
            var link: String? = null
            try {
                historyLoaded.join()
                val earlier = _messages.value
                val photoNote = sound != null && Recordings.isPhoto(sound.name) && _photoNote.value
                val newTask = !answersCard(text, earlier) && startsTask(earlier, _useEarlier.value)
                try {
                    add(db.insertMessage(true, text.ifEmpty { if (sound != null && Recordings.isPhoto(sound.name)) ONLY_PHOTO else ONLY_SOUND }, newTask))
                } catch (e: Exception) { // Such as full storage. The text is still in the input box.
                    Log.e(TAG, "The message was not stored", e)
                    _voiceProblem.value = "The message could not be stored: ${e.message}"
                    return@launch
                }
                if (_draft.value.trim() == text) write("")
                // A recording that is waiting does not belong to a typed "yes" or "no", so it stays.
                if (text.isNotEmpty() && !photoNote && answerConfirmation(text, earlier)) return@launch
                if (sound == null && Consolidation.isAskedFor(text)) return@launch planConsolidation()
                if (sound == null && scheduleAsked(text, earlier)) return@launch
                if (sound != null) {
                    link = recordings.save(sound).let { if (Recordings.isPhoto(sound.name)) Recordings.withTime(it, LocalDateTime.now()) else it }
                    // Until a note has the link, only this knows about the file.
                    settings.edit().putString(UNFILED, link).commit()
                    _recording.value = null
                    setPhotoNote(false)
                }
                // The model only corrects the caption of a photo note, afterwards. So nothing in it can become a reminder.
                if (text.isNotEmpty() && !photoNote) answer(text, earlier, newTask, link) else add(db.insertMessage(false, "The ${thing(link)} is saved."))
                link?.let { keepInNote(text, it) }
                settings.edit().remove(UNFILED).commit()
                if (photoNote && text.isNotEmpty()) link?.let { correctCaption(text, it) }
            } catch (e: IOException) {
                Log.e(TAG, "The recording was not saved", e)
                add(db.insertMessage(false, if (link == null) "The ${thing(sound?.name)} could not be saved: ${e.message}"
                    else "The ${thing(link)} is stored, but no note has a link to it: ${e.message}. The app will try again when it starts the next time."))
            } catch (e: Exception) {
                Log.e(TAG, "Message failed", e)
            } finally {
                ModelService.tell(context) { it.copy(working = false) }
                _busy.value = false
            }
        }
    }

    fun stop() {
        stopRequested = true
        engine?.stop()
    }

    /** If the model put the text of a kept recording in no note, it goes to a note for recordings. */
    private fun keepInNote(text: String, link: String) {
        val reply = _messages.value.last { !it.fromUser && it.text != CALENDAR_CHANGED }
        if (reply.cards.any { it is Card.Added && link in it.text }) return
        val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH))
        // A photo has its time beside it already.
        val body = if (Recordings.time(link) != null) listOf(text, link).filter { it.isNotEmpty() }.joinToString("\n") else "$time${if (text.isEmpty()) "" else ": $text"}\n$link"
        val existing = ownNote(link)
        val note = addToOwnNote(body)
        val card = Card.Added(UUID.randomUUID().toString(), note.id, note.title, body, createdNote = existing == null)
        edit(reply.id) {
            val said = it.text.removeSuffix(Agent.NOTHING_DONE).trim()
            it.copy(text = if (text.isEmpty() || said == "The ${thing(link)} is saved.") said else "$said\n\nThe ${thing(link)} is in \"${note.title}\".", cards = it.cards + card)
        }
        refreshNotes()
    }

    /** The note is saved already, with the caption as typed. So nothing is lost if the app ends or the user taps Stop here. */
    private suspend fun correctCaption(text: String, link: String) {
        val reply = _messages.value.last { !it.fromUser && it.cards.any { card -> card is Card.Added && link in card.text } }
        val saved = reply.text
        if (text.length > Caption.MAX) return
        edit(reply.id, save = false) { it.copy(text = "$saved Correcting the caption…") }
        var said = "$saved The caption is as you typed it."
        try {
            withModel(stopping, otherwise = {}) { gemma ->
                if (stopRequested) return@withModel
                trying(foreground)
                var answer = ""
                val names = knownNames().filter { NoteSearch.tokens(it).any { w -> w in NoteSearch.tokens(text) } }
                gemma.ask(listOf(Caption.question(text, names))) { _, all -> answer = all }
                val new = Caption.parse(answer, text)
                Log.i(TAG, "Caption of ${text.length} characters: ${if (new != null) "corrected" else if (answer.trim() == text) "was right" else "the answer was not used: $answer"}")
                if (answer.trim() == text) said = saved
                if (new != null && changeCaption(reply.id, text, new, link)) said = "$saved The caption is corrected."
            }
        } catch (_: CancellationException) {
            // The user tapped Stop.
        } catch (e: Exception) {
            Log.e(TAG, "The caption was not corrected", e)
        } finally {
            trying(false)
            edit(reply.id) { it.copy(text = said) }
            refreshNotes()
        }
    }

    private fun changeCaption(messageId: Long, old: String, new: String, link: String): Boolean {
        var done = false
        edit(messageId) { message ->
            val card = message.cards.firstOrNull { it is Card.Added && !it.undone && link in it.text } as Card.Added? ?: return@edit message
            val note = store.get(card.noteId) ?: return@edit message
            // The user may have changed the note in Obsidian in the meantime.
            if (note.body.split("$old\n$link").size != 2) return@edit message
            done = store.replaceIfUnchanged(note, note.title, note.body.replace("$old\n$link", "$new\n$link"))
            if (!done) message else message.copy(cards = message.cards.map { if (it === card) card.copy(text = card.text.replace("$old\n$link", "$new\n$link")) else it })
        }
        return done
    }

    /** A recording that was stored just before the app ended gets its link now. */
    private suspend fun fileRecording() {
        val link = settings.getString(UNFILED, null) ?: return
        historyLoaded.join()
        try {
            if (unused(Recordings.names(link)).isNotEmpty()) addToOwnNote(link)
            settings.edit().remove(UNFILED).commit()
            refreshNotes()
        } catch (e: IOException) {
            Log.w(TAG, "The recording still has no note", e)
        }
    }

    private fun thing(link: String?) = if (link != null && ".jpg" in link) "photo" else "recording"

    /** The note for photos or recordings that belong to no other note. */
    private fun ownTitle(link: String) = if (thing(link) == "photo") PHOTOS else VOICE_NOTES

    private fun ownNote(link: String) = store.all().firstOrNull { it.title.equals(ownTitle(link), ignoreCase = true) }

    private fun addToOwnNote(body: String): Note = addTo(ownTitle(body), body)

    private fun addTo(title: String, body: String): Note =
        store.all().firstOrNull { it.title.equals(title, ignoreCase = true) }?.let { store.append(it.id, body) } ?: store.create(title, body)

    private fun unused(names: List<String>): List<String> {
        val notes = store.all()
        return names.filter { name -> notes.none { name in it.body } && recordings.find(name) != null }
    }

    /** After text was removed from a note: asks what to do with recordings that no note uses any more. */
    private fun askAboutRecordings(removed: String): List<Card> = try {
        unused(Recordings.names(removed)).takeIf { it.isNotEmpty() }
            ?.let { listOf(Card.Recording(UUID.randomUUID().toString(), it)) }.orEmpty()
    } catch (e: IOException) {
        Log.w(TAG, "Recordings were left in place", e)
        emptyList()
    }

    /** The only path that deletes a recording of a note: the user's answer to the card about it. */
    fun answerRecording(messageId: Long, cardId: String, delete: Boolean) {
        scope.launch {
            edit(messageId) { message ->
                message.copy(cards = message.cards.map { if (it is Card.Recording && it.id == cardId) settle(it, delete) else it })
            }
            refreshNotes()
        }
    }

    private fun settle(card: Card.Recording, delete: Boolean): Card.Recording {
        if (card.status != ProposalStatus.PENDING) return card
        try {
            val names = unused(card.names)
            if (names.isEmpty()) return card.copy(status = ProposalStatus.OUTDATED)
            if (delete) {
                player.stop()
                // Not "any", so that each one is tried. If one can't be deleted, the question stays.
                return if (names.map(recordings::remove).all { it }) card.copy(status = ProposalStatus.APPLIED) else card
            }
            names.groupBy(Recordings::isPhoto).values.forEach { some -> addToOwnNote(some.joinToString("\n") { "![[$it]]" }) }
            return card.copy(status = ProposalStatus.DECLINED)
        } catch (e: IOException) {
            Log.w(TAG, "The recording was left in place", e)
            return card
        }
    }

    /** Looks for notes that belong together. The result is a plan to confirm, and nothing is changed. */
    fun consolidate() = send("Consolidate all my notes", null)

    private suspend fun planConsolidation() {
        val reply = db.insertMessage(false, "")
        add(reply)
        fun say(text: String, save: Boolean = true) = edit(reply.id, save) { it.copy(text = text) }
        withModel(stopping, otherwise = { say(if (stopRequested) "Stopped. Nothing was changed." else NOT_LOADED) }) { plan(it, reply) }
    }

    private suspend fun plan(gemma: GemmaEngine, reply: ChatMessage) {
        fun say(text: String, save: Boolean = true) = edit(reply.id, save) { it.copy(text = text) }
        say(READING)
        if (_meaningState.value is ModelState.Checking) meaningJob?.join() // It is loaded at the same time.
        val similar = meaning
        if (similar == null) {
            return say("This needs the small model that compares notes by meaning. Tap \"Spot similar notes\" in the menu to download it, then ask again. Nothing was changed.")
        }
        if (stopRequested) return say("Stopped. Nothing was changed.")
        val since = SystemClock.elapsedRealtime()
        fun seconds() = "${(SystemClock.elapsedRealtime() - since) / 1000.0} s"
        try {
            val inApp = if (_vault.value == null) emptyList() else db.all()
            val inVault = store.all()
            countLeft()
            val move = _leftNotes.value
            val all = if (inApp.isEmpty()) inVault else Consolidation.together(inVault, inApp, similar)
            val notes = Consolidation.eligible(all).take(Consolidation.MOST_NOTES)
            say("Comparing ${notes.size} notes\u2026", save = false)
            Log.i(TAG, "Consolidating: ${all.size} notes, ${notes.size} take part, in ${notes.distinctBy { it.folder }.size} folders, $move still in the app")
            val candidates = Consolidation.candidates(notes, similar) { !stopRequested }
            val sets = candidates.map { it.notes }
            Log.i(TAG, "Consolidating: compared after ${seconds()}, ${candidates.count { it.sure }} close sets and ${candidates.count { !it.sure }} more pairs to check")
            if (stopRequested) throw CancellationException("Stopped")
            val linked = store.linked()
            val titles = inVault.map { it.title.lowercase() }.toSet()
            // Links and instructions mean the note in the vault, if both places have one with that title.
            val stays = { note: Note ->
                !(note.id < 0 && note.title.lowercase() in titles) && Consolidation.mustStay(note, linked, _instructions.value)
            }
            gemma.reset()
            if (sets.isNotEmpty()) say("Checking set 1 of ${sets.size}\u2026", save = false)
            val found = Consolidation.find(sets, gemma::ask) { i, asked, together, answer ->
                val near = candidates.getOrNull(i)?.let { "set ${i + 1}, closeness ${"%.2f".format(java.util.Locale.ROOT, it.near)}" } ?: "once more"
                Log.i(TAG, "Consolidating: $near, ${asked.map { it.title }} -> ${together.map { it.title }} after ${seconds()}: ${answer.trim()}")
                say(if (i + 1 < sets.size) "Checking set ${i + 2} of ${sets.size}\u2026" else "Checking the result\u2026", save = false)
            }
            val groups = found.mapNotNull { Consolidation.group(it, stays) }
            Log.i(TAG, "Consolidating: done after ${seconds()}, ${groups.size} groups to propose")
            edit(reply.id) { m ->
                m.copy(
                    text = Consolidation.summary(
                        notes.size, sets.size, groups, vault = _vault.value != null, move = move,
                        by = if (gemma.which == LocalModel.GEMMA) "Gemma" else gemma.which.title, leftOut = all.size - notes.size,
                    ) + if (candidates.count { it.sure } == Consolidation.MOST_SETS) " There may be more. You can ask again afterwards." else "",
                    cards = if (groups.isEmpty() && move == 0) emptyList()
                    else listOf(Card.Plan(UUID.randomUUID().toString(), groups.map(Consolidation::planned), move = move)),
                )
            }
        } catch (e: CancellationException) {
            Log.i(TAG, "Consolidating: stopped after ${seconds()}")
            say("Stopped. Nothing was changed.")
        } catch (e: Exception) {
            Log.e(TAG, "No plan was made", e)
            say("The notes could not be compared: ${e.message}. Nothing was changed.")
        }
    }

    fun choosePlanGroup(messageId: Long, cardId: String, index: Int, chosen: Boolean) = answerCard<Card.Plan>(messageId, cardId) { card ->
        if (card.status != ProposalStatus.PENDING) card
        else card.copy(groups = card.groups.mapIndexed { i, g -> if (i == index) g.copy(chosen = chosen) else g })
    }

    /** Joins the chosen groups after the user confirmed the plan, or drops the plan. */
    fun answerPlan(messageId: Long, cardId: String, confirmed: Boolean) = answerCard<Card.Plan>(messageId, cardId) { card ->
        val chosen = card.groups.filter { it.chosen }
        when {
            card.status != ProposalStatus.PENDING -> card
            !confirmed || chosen.isEmpty() && card.move == 0 -> card.copy(status = ProposalStatus.DECLINED, outcome = "Nothing was changed.")
            else -> {
                val waiting = if (card.move == 0) 0 else _leftNotes.value
                val local = if (card.move == 0) emptyMap() else db.all().map { it.copy(id = -it.id) }.associateBy { it.id }
                val seen = chosen.flatMap { it.merge + it.keep }.distinct().associateWith { local[it] ?: store.get(it) }
                val new = if (card.move == 0) emptyMap() else moveToVault()
                val moved = waiting - if (card.move == 0) 0 else _leftNotes.value
                val results = chosen.map { group ->
                    try {
                        Consolidation.moved(group, seen::get, new, store)?.let { Consolidation.apply(it, store) }
                    } catch (e: Exception) {
                        Log.e(TAG, "A set of notes was not joined", e)
                        null
                    }
                }
                val done = chosen.filterIndexed { i, _ -> results[i] != null }
                if (done.isNotEmpty()) synchronized(events) {
                    events += "The user had notes joined: " + done.joinToString("; ") { "${it.mergeTitles.joinToString(", ")} into ${it.title}" }.take(500)
                }
                val left = chosen.size - done.size
                card.copy(
                    groups = chosen,
                    status = if (done.isEmpty() && moved == 0) ProposalStatus.OUTDATED else ProposalStatus.APPLIED,
                    outcome = (if (card.move > 0) "Moved $moved ${if (moved == 1) "note" else "notes"} to the vault. " else "") +
                        (if (waiting > moved) "${waiting - moved} could not be moved and stayed in the app. " else "") +
                        (if (chosen.isEmpty()) "" else "Joined ${done.sumOf { it.merge.size + 1 }} notes into ${done.size}.") +
                        if (left > 0) " $left ${if (left == 1) "set was" else "sets were"} left alone, because a note changed in the meantime." else "",
                    before = results.filterNotNull(),
                    doneAt = System.currentTimeMillis(),
                )
            }
        }
    }

    fun undoPlan(messageId: Long, cardId: String) = answerCard<Card.Plan>(messageId, cardId) { card ->
        if (_messages.value.firstOrNull { it.id == messageId }?.canUndo(card) != true) return@answerCard card
        val undone = card.before.map { before ->
            try {
                Consolidation.undo(before, store)
            } catch (e: Exception) {
                Log.e(TAG, "A set of notes was not put back", e)
                false
            }
        }
        val left = undone.count { !it }
        card.copy(
            before = emptyList(),
            outcome = if (left == 0) "Undone. All notes are as they were${if (card.move > 0) ", now all in the vault" else ""}."
            else "Undone, except for $left ${if (left == 1) "set" else "sets"}, because a note was edited or the trash was emptied.",
        )
    }

    private suspend fun answer(text: String, earlier: List<ChatMessage>, isNew: Boolean, recording: String?) {
        val reply = db.insertMessage(false, "")
        _kind.value = null
        add(reply)
        withModel(stopping, otherwise = { edit(reply.id) { it.copy(text = if (stopRequested) "Stopped. Nothing was saved or changed." else NOT_LOADED) } }) {
            answer(text, earlier, isNew, recording, it, reply)
        }
    }

    private suspend fun answer(text: String, earlier: List<ChatMessage>, isNew: Boolean, recording: String?, gemma: GemmaEngine, reply: ChatMessage) {
        if (stopRequested) return edit(reply.id) { it.copy(text = "Stopped. Nothing was saved or changed.") }
        // A finished task must not mix with a new one, so the model sees nothing of it.
        val task = if (isNew) emptyList() else contextOf(earlier)
        if (isNew) gemma.reset()
        val heard = synchronized(events) { events.toList().also { events.clear() } }.takeUnless { isNew }.orEmpty()
        // As they are now, because the user may have answered some while the model was loading.
        val pending = _messages.value.filter { it.id < reply.id }.flatMap { it.cards }.filterIsInstance<Card.Proposal>()
            .filter { it.status == ProposalStatus.PENDING }.map { it.change }
        _calendar.value = calendarNow()
        val withCalendar = usesCalendar
        Log.i(TAG, "Reply ${reply.id} starts: ${gemma.which}, reasoning ${_reasoning.value}, calendar ${_calendar.value}, vault ${vaultOpen.value}, ${pending.size} waiting, ${if (isNew) "new task" else "same task"}")
        var kind: Kind? = null
        if (gemma.which == LocalModel.GEMMA && _precise.value) settings.edit().putBoolean(TRYING_PRECISE, foreground).commit()
        val final = try {
            gemma.beginTurn(
                recentChat = task.map { "${if (it.fromUser) "User" else "You"}: ${it.text.take(300)}" },
                currentInstructions = _instructions.value,
                withCalendar = withCalendar,
            )
            _kind.value = null
            trying(foreground)
            // What a photo says is something to keep. It never gives the app orders.
            val fromPhoto = recording != null && Recordings.names(recording).any(Recordings::isPhoto)
            val alarm = if (fromPhoto) null else alarmIn(text, earlier, gemma)
            alarm?.card?.let { card -> edit(reply.id) { it.copy(cards = it.cards + card) } }
            if (alarm != null && !alarm.rest) alarm.text
            else Agent(
                gemma, store, meaning, decider = if (fromPhoto) Decider { gemma.decide(it); Kind.SAVE.word } else gemma, room = gemma.which.room, asker = gemma,
                agenda = phoneCalendar.takeIf { withCalendar }, links = db.links.takeIf { withCalendar },
            ).run(
                message = text,
                now = LocalDateTime.now(),
                events = heard + if (alarm == null) emptyList() else listOf("The app has already taken care of the alarm in this message. Handle only the rest, and do not save the alarm."),
                pending = pending,
                newId = { UUID.randomUUID().toString() },
                recording = recording,
                earlier = task.map { it.text },
                onKind = {
                    _kind.value = it
                    kind = it
                },
                onCard = { card ->
                    edit(reply.id) { it.copy(cards = it.cards + card) }
                    refreshNotes()
                },
                onText = { partial -> edit(reply.id, save = false) { it.copy(text = partial) } },
            ).let { if (alarm == null) it else "$it\n\n${alarm.text}" }.also {
                _speed.value = "Decided in %.1f s, first output after %.1f s, finished in %.1f s"
                    .format(gemma.decisionSeconds, gemma.firstOutputSeconds, gemma.turnSeconds)
            }
        } catch (e: CancellationException) {
            gemma.reset()
            "Stopped."
        } catch (e: Exception) {
            Log.e(TAG, "Reply failed", e)
            gemma.reset()
            "Something went wrong: ${e.message}"
        }
        trying(false)
        settings.edit().remove(TRYING_PRECISE).commit()
        Log.i(TAG, "Reply ${reply.id} ends, ${_speed.value}: $final")
        edit(reply.id) { it.copy(text = final) }
        if (withCalendar && _calendar.value is CalendarState.Ready && kind == Kind.QUESTION) suggestAfterCalendarChanges(reply.id, pending)
        if (gemma.conversations >= MOST_CONVERSATIONS) scope.launch { renew(gemma) }
    }

    /** Loads the model anew to get back the memory that its runtime does not free by itself. */
    private suspend fun renew(old: GemmaEngine) {
        engineLock.withLock {
            if (engine !== old) return
            Log.i(TAG, "The model is loaded anew after ${old.conversations} conversations")
            engine = null
            _model.value = ModelState.Checking
            old.close()
        }
        loadMissing()
    }

    private suspend fun alarmIn(text: String, earlier: List<ChatMessage>, gemma: GemmaEngine): AlarmAnswer? {
        // "At 6" after "At what time?" belongs to the message before.
        val asked = earlier.lastOrNull()?.takeIf { !it.fromUser && it.text.endsWith(AlarmForm.ASK_TIME) && text.any(Char::isDigit) }
        val message = if (asked == null) text else "${earlier.lastOrNull { it.fromUser }?.text.orEmpty()}. $text"
        if (!AlarmForm.mayBe(message)) return null
        return AlarmForm(gemma).read(message, LocalDateTime.now()) { UUID.randomUUID().toString() }.also { Log.i(TAG, "Alarm in \"$message\": $it") }
    }

    /** The only way to an alarm: a pending card and the user's answer to it. */
    fun answerAlarm(messageId: Long, cardId: String, set: Boolean) {
        scope.launch { decideAlarm(messageId, cardId, set) }
    }

    private fun decideAlarm(messageId: Long, cardId: String, set: Boolean) {
        var send: Card.Alarm? = null
        fun change(new: (Card.Alarm) -> ProposalStatus) = edit(messageId) { message ->
            message.copy(cards = message.cards.map { if (it is Card.Alarm && it.id == cardId) it.copy(status = new(it)) else it })
        }
        // Stored before it is sent. Otherwise the same card could set a second alarm if the app ended in between.
        change { card ->
            when {
                card.status != ProposalStatus.PENDING -> card.status
                !set -> ProposalStatus.DECLINED
                !AlarmForm.stillRight(card, LocalDateTime.now()) -> ProposalStatus.OUTDATED
                else -> ProposalStatus.APPLIED.also { send = card }
            }
        }
        send?.let { if (!sendToClock(it)) change { ProposalStatus.OUTDATED } }
    }

    private fun sendToClock(card: Card.Alarm): Boolean = openClock(
        Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, card.at.hour).putExtra(AlarmClock.EXTRA_MINUTES, card.at.minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true).apply {
                if (card.label.isNotEmpty()) putExtra(AlarmClock.EXTRA_MESSAGE, card.label)
                // Sunday is 1 there, and 7 here.
                if (card.days.isNotEmpty()) putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(card.days.map { it.value % 7 + 1 }))
            },
    )

    fun showAlarms() {
        openClock(Intent(AlarmClock.ACTION_SHOW_ALARMS))
    }

    private fun openClock(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Log.i(TAG, "Sent to the clock: ${intent.action}")
        true
    } catch (e: RuntimeException) { // No clock app, or it does not take alarms from others.
        Log.e(TAG, "The clock did not take it", e)
        false
    }

    /** Handles a plain typed "yes" or "no" to the changes under the latest reply, without the model. */
    /** A typed "yes" or "no" to a card belongs to the task of that card. */
    private fun answersCard(text: String, earlier: List<ChatMessage>): Boolean {
        if (Confirmation.parse(text) == null || earlier.lastOrNull()?.fromUser != false) return false
        return earlier.last().cards.any {
            it is Card.Proposal && it.status == ProposalStatus.PENDING || it is Card.Alarm && it.status == ProposalStatus.PENDING ||
                it is Card.Plan && it.status == ProposalStatus.PENDING || it is Card.Similar && it.status == ProposalStatus.PENDING
        } || earlier.takeLast(3).any { m -> m.cards.any { it is Card.Recording && it.status == ProposalStatus.PENDING } }
    }

    private fun answerConfirmation(text: String, earlier: List<ChatMessage>): Boolean {
        val answer = Confirmation.parse(text) ?: return false
        val last = earlier.lastOrNull()?.takeIf { !it.fromUser } ?: return false
        val waiting = last.cards.filterIsInstance<Card.Proposal>().filter { it.status == ProposalStatus.PENDING }
        if (waiting.isEmpty()) {
            last.cards.filterIsInstance<Card.Alarm>().singleOrNull { it.status == ProposalStatus.PENDING }?.let { alarm ->
                decideAlarm(last.id, alarm.id, answer != Confirmation.Answer.NO)
                val done = _messages.value.first { it.id == last.id }.cards.filterIsInstance<Card.Alarm>().first { it.id == alarm.id }
                add(db.insertMessage(false, when (done.status) {
                    ProposalStatus.APPLIED -> "I sent the alarm to your clock."
                    ProposalStatus.DECLINED -> "Okay, no alarm was set."
                    else -> "The alarm was not set. Please see the card above."
                }))
                return true
            }
            if (last.cards.any { it is Card.Plan && it.status == ProposalStatus.PENDING }) {
                add(db.insertMessage(false, "Please use the buttons under the plan, so that exactly what you see there is done."))
                return true
            }
            if (last.cards.any { it is Card.Similar && it.status == ProposalStatus.PENDING }) {
                add(db.insertMessage(false, "Please use the buttons above, so that the right line is replaced."))
                return true
            }
            val asked = earlier.takeLast(3).any { m -> m.cards.any { it is Card.Recording && it.status == ProposalStatus.PENDING } }
            if (asked) add(db.insertMessage(false, "Please use the buttons on the recording above, so that it is not deleted by mistake."))
            return asked
        }
        if (answer == Confirmation.Answer.YES && waiting.size > 1) {
            val ask = db.insertMessage(false, "")
            add(ask)
            // Moves the cards to the newest message, so that "yes to all" refers to them.
            edit(last.id) { m -> m.copy(cards = m.cards.filter { it !in waiting }) }
            edit(ask.id) { it.copy(text = "${waiting.size} changes are waiting. Say \"yes to all\", or answer each one.", cards = waiting) }
            return true
        }
        val results = waiting.map { decide(last.id, it.id, confirmed = answer != Confirmation.Answer.NO) }
        val outdated = results.count { it == ProposalStatus.OUTDATED }
        val said = when {
            answer == Confirmation.Answer.NO -> "Okay, nothing was changed."
            outdated > 0 -> "The note has changed since then, so ${if (outdated == results.size) "nothing" else "not everything"} was applied."
            else -> "Done."
        } + if (_messages.value.any { m -> m.id == last.id && m.cards.any { it is Card.Proposal && it.status == ProposalStatus.PENDING } }) {
            " One of your instructions uses the old title. See the card above."
        } else if (_messages.value.any { m -> m.id == last.id && m.cards.any { it is Card.Recording && it.status == ProposalStatus.PENDING } }) {
            " The recording is still here. Choose above whether to delete it."
        } else {
            ""
        }
        val reply = db.insertMessage(false, said)
        add(reply)
        return true
    }

    fun confirm(messageId: Long, cardId: String) {
        scope.launch { decide(messageId, cardId, confirmed = true) }
    }

    fun decline(messageId: Long, cardId: String) {
        scope.launch { decide(messageId, cardId, confirmed = false) }
    }

    /** The only path to an edit or deletion: it needs a pending card and the user's answer to it. */
    private fun decide(messageId: Long, cardId: String, confirmed: Boolean): ProposalStatus? {
        var outcome: ProposalStatus? = null
        edit(messageId) { message ->
            var followUps = emptyList<Card>()
            val cards = message.cards.map { card ->
                if (card !is Card.Proposal || card.id != cardId || card.status != ProposalStatus.PENDING) return@map card
                val status = when {
                    !confirmed -> ProposalStatus.DECLINED
                    attempt { applier().apply(card) } -> ProposalStatus.APPLIED
                    else -> ProposalStatus.OUTDATED
                }
                outcome = status
                // The user wants the note to stay as it is, so it is not compared with the calendar again.
                if (status == ProposalStatus.DECLINED && card.reason.isNotEmpty()) (card.change as? Change.ReplaceLine)?.let { c ->
                    db.links.all().filter { it.line == c.old.text }.forEach { db.links.remove(it.event) }
                }
                val result = when (status) {
                    ProposalStatus.APPLIED -> "The user confirmed, and this is now done"
                    ProposalStatus.DECLINED -> "The user cancelled this, so it was not done"
                    else -> "This was not done because the note or the calendar had changed"
                }
                synchronized(events) { events += "$result: ${card.change.describe()}" }
                val change = card.change
                if (status == ProposalStatus.APPLIED) followUps = followUps + askAboutRecordings(
                    when (change) {
                        is Change.ReplaceLine -> change.old.text
                        is Change.DeleteLines -> change.lines.joinToString("\n") { it.text }
                        is Change.DeleteNote -> change.body
                        is Change.RenameNote, is Change.RewriteInstructions, is Change.EventOnly -> ""
                    },
                )
                if (status == ProposalStatus.APPLIED && change is Change.RenameNote) {
                    followUps = followUps + WithInstructions.afterRename(_instructions.value, change)
                        .map { Card.Proposal(UUID.randomUUID().toString(), it) }
                }
                card.copy(status = status)
            }
            message.copy(cards = cards + followUps)
        }
        refreshNotes()
        return outcome
    }

    private fun attempt(step: () -> Boolean): Boolean = try {
        step()
    } catch (e: Exception) {
        Log.e(TAG, "The change was not made", e)
        false
    }

    fun undo(messageId: Long, cardId: String) {
        scope.launch {
            edit(messageId) { message ->
                var questions = emptyList<Card>()
                var gone: Card.Added? = null
                val cards = message.cards.map { card ->
                    if (card is Card.Added && card.id == cardId && message.canUndo(card) && attempt { applier().undo(card) }) {
                        synchronized(events) { events += "The user took back this addition to note ${card.noteId}: ${card.text.take(200)}" }
                        questions = questions + askAboutRecordings(card.text)
                        gone = card
                        card.copy(undone = true)
                    } else {
                        card
                    }
                }
                // What is no longer in the note must not go in the calendar.
                message.copy(cards = cards.filterNot { it is Card.Unscheduled && it.noteId == gone?.noteId && it.line in gone?.text.orEmpty().lines() } + questions)
            }
            refreshNotes()
        }
    }

    /** Makes a calendar entry that had to wait, if the calendar is open now. */
    fun schedule(messageId: Long, cardId: String) {
        scope.launch {
            _calendar.value = calendarNow()
            if (!_calendar.value.open) _askCalendar.value = true else {
                scheduleNow(messageId, cardId)
                refreshNotes()
            }
        }
    }

    /** Returns whether the entry is in the calendar now. */
    private fun scheduleNow(messageId: Long, cardId: String): Boolean {
        var added = false
        edit(messageId) { message ->
            val card = message.cards.firstOrNull { it is Card.Unscheduled && it.id == cardId && it.status == ProposalStatus.PENDING } as Card.Unscheduled? ?: return@edit message
            val now = LocalDateTime.now()
            fun settled(status: ProposalStatus, entry: Entry = card.entry) = message.copy(cards = message.cards.map { if (it.id == cardId) card.copy(status = status, entry = entry) else it })
            if (card.entry.run { if (rule != null) rule.first(start.toLocalDate(), start.toLocalTime(), now) == null else (if (allDay) end else start) <= now }) return@edit settled(ProposalStatus.OUTDATED)
            val done = try {
                applier().schedule(card, now)
            } catch (e: Exception) {
                Log.e(TAG, "The waiting entry was not made", e)
                null
            } ?: return@edit message
            added = true
            synchronized(events) { events += "The entry \"${card.entry.title}\" is in the calendar now: ${done.entry.whenText}" }
            val text = message.cards.firstOrNull { it is Card.Added && !it.undone && it.noteId == card.noteId && card.line in it.text.lines() } as Card.Added?
            // The card of the note then shows the entry too, and its Undo takes back both.
            if (done.line == null || text == null) settled(ProposalStatus.APPLIED, done.entry)
            else message.copy(cards = message.cards.filter { it.id != cardId }.map {
                if (it !== text) it else text.copy(text = text.text.lines().joinToString("\n") { l -> if (l == card.line) done.line else l }, entry = done.entry)
            })
        }
        return added
    }

    fun skipSchedule(messageId: Long, cardId: String) = answerCard<Card.Unscheduled>(messageId, cardId) {
        if (it.status == ProposalStatus.PENDING) it.copy(status = ProposalStatus.DECLINED) else it
    }

    /** "Add it to my calendar now": makes the entries that had to wait, without the model. */
    private suspend fun scheduleAsked(text: String, earlier: List<ChatMessage>): Boolean {
        val waiting = earlier.flatMap { m -> m.cards.filterIsInstance<Card.Unscheduled>().filter { it.status == ProposalStatus.PENDING }.map { it to m.id } }
        val asked = Waiting.asked(text, waiting.map { it.first }) ?: return false
        _calendar.value = calendarNow()
        if (!_calendar.value.open) {
            add(db.insertMessage(false, "The calendar \"${Entry.NAME}\" is still not open in your calendar app, so nothing was added. Please open it there first, and then ask me again."))
            _askCalendar.value = true
            return true
        }
        val done = asked.filter { card -> scheduleNow(waiting.first { it.first.id == card.id }.second, card.id) }
        refreshNotes()
        val failed = asked - done.toSet()
        add(db.insertMessage(false, listOfNotNull(
            if (done.isEmpty()) null else "Added to your calendar: ${done.joinToString("; ") { "${it.entry.title}, ${it.entry.whenText}" }}.",
            if (failed.isEmpty()) null else "Not added: ${failed.joinToString("; ") { "${it.entry.title}, ${it.entry.whenText}" }}. " +
                if (failed.all { it.entry.start <= LocalDateTime.now() }) "That time has passed." else "Please try again.",
        ).joinToString("\n\n")))
        return true
    }

    /** Adds text that was left out because it is saved already. */
    fun addAgain(messageId: Long, cardId: String) = answerCard<Card.Duplicate>(messageId, cardId) { card ->
        if (card.status != ProposalStatus.PENDING) card
        else card.copy(status = if (store.append(card.noteId, EventLine.words(card.text)) != null) ProposalStatus.APPLIED else ProposalStatus.OUTDATED)
    }

    /** The user's answer about an older line that is much like new text. Only this can remove the older line. */
    fun answerSimilar(messageId: Long, cardId: String, replace: Boolean) = answerCard<Card.Similar>(messageId, cardId) { card ->
        when {
            card.status != ProposalStatus.PENDING -> card
            !replace -> card.copy(status = ProposalStatus.DECLINED)
            applier().replaceOld(card) -> {
                synchronized(events) { events += "The user replaced \"${card.old.text.take(120)}\" in note ${card.noteId} (${card.noteTitle}) with the new text" }
                card.copy(status = ProposalStatus.APPLIED)
            }
            else -> card.copy(status = ProposalStatus.OUTDATED)
        }
    }

    private inline fun <reified T : Card> answerCard(messageId: Long, cardId: String, crossinline answer: (T) -> Card) {
        scope.launch {
            try {
                edit(messageId) { m -> m.copy(cards = m.cards.map { if (it is T && it.id == cardId) answer(it) else it }) }
            } catch (e: IOException) {
                Log.w(TAG, "The note was not changed", e)
            }
            refreshNotes()
        }
    }

    /** Clears the conversation. The notes stay. */
    fun clearChat() = startOver {}

    /** Switches to the vault at [path], or back to the notes in this app. The chat refers to the old notes, so it is cleared. */
    fun useVault(path: String) = startOver {
        settings.edit().putString(VAULT, path).commit()
        db.forgetFiles()
        _vault.value = path
        store = openStore()
        countLeft()
        recordings = openRecordings()
        refreshNotes()
    }

    /** Sound files in the app that none of the [notes] left in the app has a link to. */
    private fun leftRecordings(notes: List<Note>): List<File> =
        Recordings.allInApp(context.filesDir)
            .filter { sound -> notes.none { sound.name in it.body } }.sortedBy { it.name }

    private fun countLeft() {
        val notes = db.all()
        _leftNotes.value = if (_vault.value == null) 0 else notes.size + leftRecordings(notes).size
    }

    /** The user's tap on "Move to vault". */
    fun moveLeftNotes() {
        if (_vault.value == null || !checkVault() || !_busy.compareAndSet(false, true)) return
        scope.launch {
            try {
                moveToVault()
            } finally {
                refreshNotes()
                _busy.value = false
            }
        }
    }

    /**
     * Moves what was kept in the app before a vault was chosen to that vault. Call only after the user agreed.
     * Each item leaves the app only once it is there. Returns the new numbers, by the negative of the old ones.
     */
    private fun moveToVault(): Map<Long, Long> {
        val new = HashMap<Long, Long>()
        try {
            for (note in db.all().reversed()) {
                val sounds = Recordings.names(note.body).distinct().mapNotNull(Recordings.inApp(context.filesDir)::find)
                val body = sounds.fold(note.body) { text, sound -> text.replace("![[${sound.name}]]", recordings.copy(sound)) }
                val moved = if (note.title.equals(VOICE_NOTES, ignoreCase = true)) addTo(VOICE_NOTES, body) else if (note.title.equals(PHOTOS, ignoreCase = true)) addTo(PHOTOS, body) else store.create(note.title, body, note.created)
                if (!moved.body.endsWith(body.replace("\r\n", "\n").removeSuffix("\n"))) throw IOException("A note was not copied in full")
                db.deleteIfUnchanged(note)
                new[-note.id] = moved.id
                val waiting = db.all()
                sounds.filter { sound -> waiting.none { sound.name in it.body } }.forEach { it.delete() }
            }
            for (sound in leftRecordings(emptyList())) {
                addToOwnNote(recordings.copy(sound))
                sound.delete()
            }
        } catch (e: IOException) {
            Log.e(TAG, "Not everything was moved", e)
        }
        countLeft()
        return new
    }

    suspend fun findVaults(): List<String> = withContext(Dispatchers.IO) {
        VaultNotes.find(Environment.getExternalStorageDirectory()).map { it.path }
    }

    private fun canOpenVault() = _vault.value.let { it == null || File(it).list() != null }

    private fun checkVault() = canOpenVault().also { _vaultOpen.value = it }

    private fun openStore(): EditableNotes =
        WithInstructions(_vault.value?.let { VaultNotes(File(it), db) } ?: db, instructionStore)

    private fun openRecordings(): Recordings = _vault.value?.let { Recordings.inVault(File(it)) } ?: Recordings.inApp(context.filesDir)

    /** Adds [rule] below the instructions, which stay as they are. Returns false if there is no room for it. */
    fun addInstruction(rule: String): Boolean = synchronized(instructionStore) {
        val new = WithInstructions.clean(rule)
        val current = instructionStore.text
        if (new.isEmpty() || !WithInstructions.fits(current, new)) return false
        instructionStore.text = if (current.isEmpty()) new else "$current\n$new"
        true
    }

    private fun knownNames() = Names.known(Names.parse(_names.value), instructionStore.text, _notes.value)

    /** Names that speech should be spelled with, in the app's own storage like the instructions. */
    fun saveNames(text: String) {
        val clean = Names.parse(text).joinToString("\n")
        instructionFile.edit().putString(NAMES, clean).commit()
        _names.value = clean
    }

    /** Saves what the user typed on the instructions screen. */
    fun saveInstructions(text: String) {
        synchronized(instructionStore) { instructionStore.text = WithInstructions.clean(text).take(WithInstructions.MAX_CHARS) }
    }

    private fun startOver(then: () -> Unit) {
        if (!_busy.compareAndSet(false, true)) return
        scope.launch {
            try {
                historyLoaded.join()
                if (engine != null) engineLock.withLock { engine?.reset() } // One that is still loading knows nothing yet.
                synchronized(events) { events.clear() }
                // Unanswered questions about recordings go away with the chat, so those recordings are kept.
                _messages.value.flatMap { it.cards }.filterIsInstance<Card.Recording>().forEach { settle(it, delete = false) }
                synchronized(_messages) {
                    db.clearMessages()
                    _messages.value = emptyList()
                }
                then()
                refreshNotes()
            } finally {
                _busy.value = false
            }
        }
    }

    fun exportMarkdown(): String =
        store.all().joinToString("\n\n") { "## ${it.title}\n\n${it.created?.let { at -> "Created ${Created.describe(at)}\n\n" }.orEmpty()}${Recordings.describe(it.body)}" } + "\n"

    private fun add(message: ChatMessage) {
        synchronized(_messages) { _messages.value += message }
    }

    private fun edit(id: Long, save: Boolean = true, change: (ChatMessage) -> ChatMessage) {
        synchronized(_messages) {
            _messages.value = _messages.value.map { old ->
                if (old.id != id) old else change(old).also { if (save && it != old) db.updateMessage(it) }
            }
        }
    }

    private fun refreshNotes() {
        checkVault()
        _notes.value = try {
            store.all()
        } catch (e: IOException) {
            Log.w(TAG, "Notes could not be read", e)
            emptyList()
        }
        index()
    }

    private companion object {
        const val TAG = "ChatController"
        const val MODEL = "model"
        const val REASONING = "reasoning"
        const val CALENDAR = "calendar"
        const val CALENDAR_CHANGED = "Your calendar has changed. Should the notes follow?"
        const val OFFER_CALENDAR = "offer_calendar"
        const val CALENDAR_ASKED = "calendar_asked"
        const val TUTORIAL_OPEN = "tutorial_open"
        const val NO_CALENDAR = "no_calendar"
        const val TRYING = "trying"
        const val PRECISE = "precise"
        const val TRYING_PRECISE = "trying_precise"
        private const val ASKED_TO_NOTIFY = "asked_to_notify"
        const val EARLIER = "use_earlier"
        const val VAULT = "vault"
        const val INSTRUCTIONS = "text"
        const val NAMES = "names"
        const val OFFER_MEANING = "offerMeaning"
        const val KEEP = "keep_recording"
        const val BACKGROUND_HINT = "background_hint"
        const val DRAFT = "draft"
        const val LOADED = "loaded_models"
        const val LOAD_SECONDS = "load_seconds"
        const val NOT_LOADED = "The model could not be loaded, so nothing was done. Please send the message again when it is ready."
        const val UNFILED = "unfiled_recording"
        const val READING = "Reading your notes\u2026"
        const val ONLY_SOUND = "(voice recording)"
        const val ONLY_PHOTO = "(photo)"
        const val PHOTOS = "Photos"
        const val PHOTO_NOTE = "photo_note"
        const val PHOTOS_ON_CPU = "photos_on_cpu"
        const val TRYING_PHOTO = "trying_photo"

        /** Longest side in pixels, while cropping and in the note. Gemma itself sees about 700 by 930. */
        const val OPEN_SIZE = 3000
        const val KEEP_SIZE = 2000
        const val NOT_PRECISE = "\"Exact numbers\" is off now, because the app ran out of memory or could not use it. Gemma may get digits wrong in long chats. You can turn it on again under Model."

        /** Each conversation leaves about 45 MB behind, so after this many the model is loaded anew. */
        const val MOST_CONVERSATIONS = 40
        const val VOICE_NOTES = "Voice notes"
    }
}
