# Notes Chat

A chat interface to your notes, with a language model running on the phone: Gemma 4 E4B, or optionally NVIDIA's Nemotron 3.5 Bolt E4B. Built for the Galaxy S23 Ultra.

- **New text** is saved immediately, to a matching note or a new one. Each addition has an Undo button for three hours.
- **Duplicates:** text you have already is not saved twice. If a new line is like an older one, also in other words or across Hindi and English, both are kept and the app offers to replace the older one.
- **Edits, renames and deletions** appear as a card showing the exact text affected. Nothing happens until you tap the button or type "yes".
- **Questions** are answered from your notes.
- **Dates:** "tomorrow" is saved with its date. Lines with a weekday get the day they were noted.
- **Calendar and reminders:** once connected, "dentist on Tuesday at 4" or "remind me tomorrow at 11 to call the bank" goes in a note and in your calendar, which your calendar app shows and alerts for.
- **Speech:** tap the microphone and talk in Hindi, English or a mix, for up to three minutes. The words appear in the input box in Roman letters. Nothing is used until you have checked them and tapped Send.
- **Voice recordings:** while listening, turn on *Keep the recording, up to 30 seconds*. The sound is stored with the note you send and can be played from it.
- **Instructions:** say something like "from now on, all my todo tasks should go in one note", or open *Instructions* in Settings. They apply to every later message. "Add a rule: ..." only ever adds below the others. "Reorganise my rules into one paragraph" suggests a new wording, which replaces the old one once you confirm it.
- **Obsidian:** pick a vault under *Obsidian vault* in Settings, and the notes are the Markdown files in it. Until then they are kept in the app.

## Install

Get the newest `NotesChat-<version>.apk` from [Releases](https://github.com/varun729/NotesChat/releases) and open it on the phone.

When the app is opened for the first time, a tutorial of seven short pages shows what it can do. *Tutorial* in the menu opens it again.

### Updates

*Check for updates* in Settings asks GitHub for the latest release. *Update* works only if that is newer than the installed version. It downloads the APK file, checks that it is complete and signed with the same key, and hands it to Android, which asks before installing it. The app never checks by itself.

### Phones

| Phone | State |
|---|---|
| Galaxy S23 Ultra, 12 GB | Supported: the only phone that the app is used and tested on |
| Galaxy S24 Ultra, S25 Ultra, S26 Ultra, Xiaomi 17 Ultra | Expected to work, but not tested |

All others are unsupported. The app needs Android 14, a 64-bit ARM processor, about 12 GB of memory, 5 GB of free storage, and a GPU that LiteRT-LM can use through OpenCL. Phones with an Exynos 2600, such as some Galaxy S26, are known to fail in LiteRT-LM ([issue 2114](https://github.com/google-ai-edge/LiteRT-LM/issues/2114)).

## Build

**GitHub:** the "Build APK" action runs the tests and builds the app on every push. For the phone, use the APK under [Releases](https://github.com/varun729/NotesChat/releases). The artifact `test-build-do-not-install` of each run is only for checking: it is signed with a new debug key each time, so Android refuses to install it over another build. On `main`, a new `versionName` is also signed with the owner's key and published under Releases.

**Linux VM (exe.dev):** run `scripts/vm-build.sh`. It installs the build tools, runs the tests and puts the APK in `out/`. Add `--ui` to also start the app in an emulator, if the VM has `/dev/kvm`.

**Computer:** open the folder in a current Android Studio, or run `./gradlew installRelease` with the phone connected (JDK 21, Android SDK).

On first launch, tap **Download model** (3.7 GB, once, and 165 MB for the small model that compares meanings). The first load compiles GPU programs and takes longest.

### Signing

Android installs an update over the old version, and keeps the instructions and any notes in the app, only if both are signed with the same key. To use a key of your own, put `keystore.properties` in this folder:

```
file=personal.keystore
alias=noteschat
password=...
```

Keep that file and the keystore out of the repository; `.gitignore` already excludes both. Without them, the debug key of the computer is used. For signed releases on GitHub, the repository has two Actions secrets: `SIGNING_KEY`, the keystore as base64 text, and `SIGNING_PASSWORD`. In a fork, also change `CERTIFICATE` in `scripts/signed-build.sh` to that of your own key.

Never publish the key: anyone who has it can make an "update" that installs over your app.

## How changes are kept safe

The model has no way to edit or delete. `Agent` and `NoteTools` receive `AppendOnlyNotes`, an interface with only read, create and append. The model's change tools create a pending `Card.Proposal`. Only `ChangeApplier`, called from `ChatController.decide` after your answer, holds `EditableNotes`. It applies a change only if the note still contains the text you were shown.

## The decision step

Every message is handled in two steps (`core/Decision.kt`). First the model only names the kind of request: save, question, change, delete, rule, chat or several. Then it handles the message, and `NoteTools` refuses the tools that do not fit that kind. A question can't save or change anything, for example. An unclear decision blocks nothing.

Both steps run in one conversation with Gemma 4 E4B, so the message is processed once. Other models tried on 76 test messages in English, Hindi and Hinglish:

| Model | Right | Size |
|---|---|---|
| Gemma 4 E4B, already in the app | 71 of 76 | no extra download |
| EmbeddingGemma 2 270M, fitted on 245 example messages | 59 of 76 | 165 MB |
| Laya multilingual, not trained for this | 34 of 76 at best | 678 MB |

The prompt was adjusted after a first run on the same messages, so expect somewhat lower accuracy on new ones. Do not use the runtime's `responseFormat` to restrict the decision: in LiteRT-LM 0.21.0 the restriction stays on for the answer.

## Duplicates and similar lines

`core/Similar.kt` compares each new line with the saved ones, after the model has chosen where to put it.

- **The same line** is left out, and a card says where it is, with *Add it again*. A short item such as "milk" counts only within one note. Finished tasks (`- [x]`) do not count.
- **A similar line** is saved as usual. A card shows the older line with *Replace* and *Keep both*. Nothing old changes without that tap.
- **Similar meaning** uses EmbeddingGemma 2 (270M, text) on the CPU, through the same LiteRT-LM library (`llm/MeaningEngine.kt`). Each line becomes a vector once, stored in the app under a hash of its text, never in a vault. Without this model, only shared words count.

Notes that are close in meaning to a message are also shown to Gemma, so that "bijli wale ka number" finds the note "Electrician contact".

On 52 new lines (English, Hindi and Hinglish) that were not used to choose the limits:

| | Rewordings found | Unrelated lines flagged |
|---|---|---|
| By meaning | 20 of 26 | 3 of 26 |
| By shared words only | 10 of 26 | 1 of 26 |

## Calendar and reminders

Optional, and only with Gemma. The app has no alerts of its own: it writes to Android's calendar storage, and your calendar app shows the entries, alerts, and syncs them with Google.

**Set up once:** create a calendar named exactly `Notes Chat` at [calendar.google.com](https://calendar.google.com) in a browser, because Android apps can't create one in a Google account. Check in your calendar app that it is switched on. Then choose *Calendar and reminders* in the app's menu and allow access.

- On first use, the app asks the user to open `Notes Chat` in the default calendar app, with a button that opens it.
- While that calendar is missing, switched off or not allowed, a message with a day or time goes in the notes, and its entry waits on a card with the day and time worked out. Once the calendar is open, *Add to calendar* on the card makes the entry, and so does asking in the chat, such as "add it to my calendar now". The model is not needed for that.
- The app writes only to the calendar named `Notes Chat`, and only while it is switched on in your calendar app, because Android gives no alerts otherwise. It reads the others that are switched on, to answer questions such as "am I free on Monday?".
- **Events** last an hour unless you say otherwise, with an alert 30 minutes before. **Reminders** alert at their time, or at 9:00 if you gave only a day. A day without a time makes an all-day event, with an alert the day before.
- The note gets the date and the words "calendar entry created", for example `Dentist Tuesday at 4 (Tue 29 Dec 2026, 4:00 pm, calendar entry created)`. That is written only after the entry exists. Lines go in the note that your instructions name or that fits, or in "Reminders".
- Adding happens immediately, and one *Undo* takes back both. Moving, cancelling or marking done (✓) is one confirmation for both. If either has changed since, neither is touched. The note is changed first, because it can be put back exactly if the calendar then fails.
- If the calendar can't be written, the text is still saved in the notes, and the app says that there is no entry. If the model stops early, the app makes the entry itself when the message names one clear day, and otherwise saves the message word for word.
- If you move or delete an entry in a calendar app, Notes Chat offers to update the note the next time you open it, unless another change is still waiting for your answer. If you edit the line in Obsidian, the calendar stays as it is.
- "Remind me every Tuesday and Thursday at 6 to ..." makes one repeating entry. It understands every day, chosen weekdays, weekdays and weekends, every week, month or year, every 2 or 3 of these, and an end such as "until 5 January" or "for 10 days", in English and Hindi. The app works the rule out from the words itself, not with the model. Anything else, such as "every 2 hours", is saved as a note only, and the reply says why.
- *Undo* or "stop the medicine reminder" deletes the whole series. A single day, or another time, can only be changed in the calendar app. Words such as "weekly sync Monday at 10" can mean either, so they make one entry.

Days and times are not taken from the model's tool call. `core/WhenForm` asks the model one short question at a time, in a small conversation of its own: which day, which date, month and year, which hour, which minutes, am or pm. Each has options to pick from. `DateCheck` in `core/Agenda.kt` reads the user's words as well ("Tuesday", "kal", "3 January", "5 pm"), and where they leave no doubt, they decide. The model holds `AddOnlyAgenda`, which can't change or remove entries; only `ChangeApplier` can, after your answer.

Measured with Gemma and reasoning, on two CPU cores, one run each (`scripts/bench`). The date of every entry that was added was right.

| | Right |
|---|---|
| 35 requests about events and reminders (`calendar.txt`), version 0.14 | 35 |
| The 54 requests below, with a calendar connected | 50 (51 without) |

## New tasks

Each message is a task of its own: the model starts afresh and sees none of the chat before it. Only when the app has just asked you something does your answer keep that question in view. Changes that still wait for your answer stay known, too.

To refer to what was said before, as in "and when is it?", turn off the switch **New task each time** above the input box. Your next messages then go on with the same task until you turn it on again.

A dotted line in the chat marks where each new task starts. It appears when you send the message, and what is above it is unknown to the model. In a long task, the model may only see its last four messages.

## Alarms

"Set an alarm for 6 am", "wake me in 20 minutes", "alarm at 6:30 on weekdays", "recurring alarm at 6 am on Tuesday and Thursday" or "subah 6 baje jaga dena" makes a card. *Set alarm* on it sends the alarm to the phone's Clock app. It also sends a name, which most Clock apps show: what the message says the alarm is for, or otherwise "Wake up" or "Morning alarm". It waits for that tap because Android lets no app take an alarm back, see the alarms that exist, or change them. A single alarm can be at most 24 hours away, since Android passes on only the hour and minute. For later days the app suggests a calendar reminder.

`core/AlarmForm` finds out the details with short questions to the model, like `WhenForm`, so the chat's prompt does not get longer. There is no tool for alarms.

## YouTube Music (test)

A first step only: *YouTube Music (test)* in Settings signs in with Google and lists your playlists through the official YouTube Data API. The permission it asks for (`youtube.readonly`) can't change anything. The app does not store or log the sign-in. It needs a Google Cloud project with that API switched on, and an Android OAuth client for the package name and signing key shown there. A fork needs its own.

## Logs

The app logs what it does: each message, what the model asked for and got, errors, and why Android last ended the app. The newest 100 MB stay in the app's own storage. They are not backed up, and uninstalling the app deletes them. *Logs* in Settings saves a copy as a zip file or deletes them. They contain your messages and parts of your notes and calendar, and the app sends them nowhere.

## Consolidating notes

*Consolidate notes* in the menu, or "consolidate all my notes" in the chat, looks for notes that belong together. With a vault, the plan covers the notes in the vault together with any that are still in the app, and those move to the vault first. Without one, it covers the notes in the app. It first describes the plan: how many notes would become how many, and which note takes in which. Each set has a checkbox. Nothing changes before the user confirms.

- **Finding:** EmbeddingGemma 2 proposes sets of notes close in meaning, within one folder, and up to 8 of the closest pairs that are not in a set together, however close they are. Gemma 4 then names the subject of each note and says which have the same one. If it puts three or more together, each is compared once more with the most typical one. On three made-up vaults (79 notes) it proposed 24 of 26 pairs that belong together, and one note too many: the school notes of two children became one set. Version 0.21 found 18 and no wrong ones. `scripts/bench/Consolidate.kt` measures this.
- **The reply** says how many notes were compared, how many sets Gemma checked and how many notes took no part. The logs have each set with Gemma's answer.
- **Joining** (`core/Consolidation.kt`) is done by code, not by a model. The longest note stays and takes in the others word for word, each under a heading with its old title. Exact repeats of a line are left out only between plain lists with the same title. The other files move to `.trash`.
- **Left alone:** notes that others or a canvas link to, notes with properties, and notes named in the instructions are never merged away, but can take in others. Daily notes, templates, drawings, empty and very long notes take no part.
- **Undo**, for three hours after joining, puts all files back, unless the joined note was edited since or `.trash` was emptied. The version of the joined note from before is kept in `.trash` too. Notes that moved to the vault stay there. Without a vault, the old versions are kept in the app until the chat is cleared.
- A set is skipped if one of its notes changed after the plan was made.

## Instructions

The user's instructions are part of the model's system prompt, up to 1,200 characters. To the model they are note 0 (`core/Instructions.kt`), so changing or removing one goes through the same confirmation as any edit. They are kept in the app's own storage (`instructions.xml`, key `text`), never in an Obsidian vault. They stay when the app is updated, the chat is cleared or the vault is changed. Do not rename that file or key, or an update would lose them.

Adding never touches the rules that are there. If a message asks to add a rule, `NoteTools` refuses every tool that would alter the others, and drops any existing rules the model repeats. Reorganising (`rewrite_instructions`) shows the old and new text for confirmation. If a rule seems to be missing, the model is asked once to put it back, and after that the card lists it. "Stop doing that" removes only the sentence concerned, also from a paragraph, after confirmation.

A changed instruction means processing the system prompt again. `ChatController` does that in the background as soon as the reply is finished.

Notes named in an instruction are always listed for the model. After a note is renamed, the app offers to update the instructions that name it. Creating a note with an existing title adds to that note.

## Speech

Gemma 4 E4B also does the speech recognition, so there is no second model. `core/Speech.kt` cuts long speech at pauses, because the model hears at most 30 seconds at once. Transcription uses a separate conversation without tools, and `ui/Composer.kt` only fills the input box.

Measured on 12 clips of the CoSHE-500 Hinglish set (4.6 minutes), on two CPU cores, comparing by sound so that Devanagari and Roman spellings count as equal:

| Model | Sound error | English words found | Time per second of audio |
|---|---|---|---|
| Gemma 4 E4B, the prompt used here | 7.8% | 95.7% | 0.58 s |
| Whisper-Hindi2Hinglish-Apex, 8-bit | 6.4% | 96.2% | 1.48 s |

Do not put an example sentence in the transcription prompt. With one, the model returned that sentence for plain noise.

### Names

Gemma writes names as it hears them, so one name can come out in several spellings. *Family and Friends* in Settings holds the right ones. They are kept in the app's own storage, like the instructions. Capitalised words in the instructions, and in notes whose title mentions family, names, people, contacts or friends, are used too.

`core/Names.kt` does two things with them: the request to write down speech lists the names, and afterwards a capitalised word that sounds the same as a name ("Ishan") gets its spelling ("Ishaan"). As with all speech, the user checks the text before it is sent.

## Voice recordings

`core/Recordings.kt` stores a kept recording as a WAV file (16 kHz mono, about 1 MB for 30 seconds) and adds a line such as `![[Voice 2026-12-25 143000.wav]]` under the text in the note. In a vault, the files go in its `Recordings` folder and Obsidian plays them from that line.

- Recording stops by itself at 30 seconds. The switch is off at first, and the app remembers it.
- You check the words before sending, as with any speech. A recording can also be sent without words.
- If the model does not put the message in a note, the app adds it to a note called "Voice notes", so the recording is not lost.
- The model sees only "(voice recording)" in place of the file name.
- A recording file is deleted only after you confirm that deletion itself. When the last text that uses it is deleted or undone, a card asks "Delete the recording too?", and the file stays until you answer. *Keep* puts it in "Voice notes", and so does clearing the chat without answering. In a vault, a deleted recording moves to `.trash`.
- Until it is sent, a new recording waits in the app's own storage.
- Removing a recording that is not sent yet, or cancelling while one is being kept, also asks first.

## Photos

Tap the camera in the input box to take a photo or choose one from the gallery, or share a picture to Notes Chat from another app. Then drag the corners to the part with the text. Gemma, the same model as for the chat, reads it on the phone.

- *Photo note* keeps the picture as it is, with a caption if you like, in the note "Photos". Gemma corrects the spelling, capitals, punctuation and sentences of the caption, after the note is saved. If its version adds, drops or changes a word, number, name or link beyond that, the caption stays as typed. Gemma does not see the photo, and nothing in the caption can become a reminder or a calendar entry. *Read text* is for the text in the picture.
- Each photo in a note has the time when it was saved beside it, for example `![[Photo 2026-12-30 151200.jpg]] 30 Dec 2026, 3:12 pm`.
- If the camera prints the date, the time or the name of the phone on the photo, those lines are left out of the text. That needs the time to be that of the photo and nothing else in the line, so dates on the paper stay.
- The text goes to the input box. Nothing is saved until you have checked it and tapped Send, because a model can misread a letter or a digit. You can write above it where it should go, such as "add this to the shopping list:".
- Hindi in Devanagari, Hindi in Latin letters and English all stay as they are written. Only Devanagari digits become ordinary ones, so that dates and phone numbers work.
- The text is saved in the words that you sent. If the model wants to write it differently, the app saves your text instead, and lines that the model leaves out are added below.
- What a photo says is only ever saved. It can't delete, change or set anything.
- After the crop comes a second step, where the S Pen or a finger can draw on the chosen part in red or white. While the pen touches the screen or hovers over it, and for five seconds after, touches by a finger or a resting hand are ignored. *Back* returns to the crop and keeps the drawing, and *Undo* takes back the last line. The drawing becomes part of the photo in the note, and Gemma reads the photo with it. A photo in the gallery stays as it was.
- The cropped photo, at most 2,000 pixels long and without the place where it was taken, goes in the folder `Images` of the vault, and the note gets a line such as `![[Photo 2026-12-28 225700.jpg]]`. As with recordings, a photo is deleted only after you confirm that deletion itself.
- This model file sees a picture at about 700 by 930 pixels, so a close crop helps with small text.
- Photos are read on the GPU. If that fails once, the CPU does it from then on.

## Obsidian vaults

Once a vault is picked, all notes and recordings go into it and nowhere else. If the vault can't be opened later, the app says so and takes no messages until it is back or another one is chosen.

Notes from before a vault was picked are still in the app at that point. A line above the message box says how many there are, with *Move to vault*, and *Consolidate notes* moves them too. A note leaves the app only after it is in the vault.

The app always stores the instructions, the names of family and friends, the settings, the models, and the chat. The chat can repeat lines from notes until you clear it.

`core/VaultNotes.kt` works on the vault's `.md` files. File names are titles, new notes go in the vault's top folder, and deleted notes move to its `.trash` folder. Front matter, line endings and the final newline are kept. A file that changed in Obsidian after a change was suggested is left alone.

- Every new note starts with the property `created`, for example `created: 2026-12-29T15:25:00`, which Obsidian shows as date and time. The app shows it above the note and never changes it. The model does not see it. Notes from before version 0.27, and notes made in Obsidian, get none. When notes are joined, the time of each one that goes is written under its heading.
- The vault must be in device storage. Obsidian's own app storage can't be reached by other apps.
- The app needs Android's "All files access" to reach the vault. It reads only the vault you choose.
- Renaming a note here does not update links to it in other notes. Rename in Obsidian when that matters.

## Moving to another phone

*Backup and Restore* in Settings saves the instructions, the names of family and friends and the settings to one file. On the new phone, the same dialog shows what a file holds and adds what is missing after you confirm. It never removes anything. Notes, photos and recordings are in the vault, which you copy as a folder. The calendar comes back with the Google account. The chat and the model are not moved.

Xiaomi phones close apps in the background. There, the app shows once which two settings prevent that, and *Keep the app running* in the menu shows it again.

## How the model is run

See `llm/GemmaEngine.kt`.

| Choice | Reason |
|---|---|
| GPU (Adreno 740, OpenCL) | No NPU build of this model is published for the Snapdragon 8 Gen 2 |
| Speculative decoding, adaptive, lenience 0 | Faster output from the model's built-in drafter, without changing the output distribution |
| System prompt processed once, then cloned | A fresh conversation does not process the prompt, tools and instructions again |
| 4096-token context, restarted after about 1000 tokens of chat | Small key-value cache; recent messages are carried over |
| Relevant notes placed in the prompt | Most questions need no search round trip |
| Constrained decoding | Valid tool calls |

### Exact numbers

LiteRT-LM calculates with 16-bit numbers on the GPU. With Gemma 4, digits then come out wrong once a chat has more than about 2,048 tokens ([4001](https://github.com/google-ai-edge/LiteRT-LM/issues/4001), [4749](https://github.com/google-ai-edge/LiteRT-LM/issues/4749)). A Galaxy S23 Ultra wrote the year 2026 as "206" and 8 pm as "208:000". A CPU does not show this, so the benchmarks here don't either. The app does three things about it:

- It loads Gemma with 32-bit numbers, which needs about 1.7 GB more memory. If that fails, or the app runs out of memory while it is on, it goes back to 16 bits and tells you. *Exact numbers* under *Model* in Settings switches this.
- Dates and times come from short questions, far below that limit.
- `core/Numbers` compares every number that goes into a note with the user's message. A line with another number is replaced by the user's own words. If an answer has a number that is not in the notes, the lines from the notes follow it.

While the model is in memory or a message is answered, a foreground service (`ModelService`) with a silent notification runs. A reply goes on if the user leaves the app, and Android is less likely to close the app for its memory. *Free the memory* in the notification unloads the model; it loads again when the app is opened. The notification is only visible if the user allows it, but the service runs either way.

### Reasoning

Under *Model* in Settings, *Reasoning* is on at first. The model then thinks before it handles a message, up to 400 tokens with Gemma and 150 with Bolt. The decision about the kind of message gets no more than one token of thought. In LiteRT-LM 0.21.0, thinking can't be switched off for a single message (0 is ignored), but a limit of 1 token works.

If the model calls no tool for a message that needs one, it is asked once more. If still nothing happened, the app says so, whatever the model claims. If the model fails while saving, the app saves the text as it is.

### Models compared

*Model* in Settings switches to Nemotron 3.5 Bolt E4B, which is Gemma 4 E4B trained further by NVIDIA. The published LiteRT-LM file has a context of 2,048 tokens, half of what Gemma uses here, no audio encoder and no drafter. So it gets a shorter prompt and shorter excerpts of notes, and starts afresh with each message. For speech, the app loads Gemma and then goes back. If the app crashes while Bolt is loading or answering, it starts with Gemma the next time.

Whole requests, from the message to the resulting cards and answer (`scripts/bench`: 54 requests in English and Hinglish, December 2026, two CPU cores, one run each):

| | Right | Median time |
|---|---|---|
| Version 0.10: Gemma, no reasoning | 45 of 54 | 10 s |
| Version 0.11: Gemma, no reasoning | 48 of 54 | 11 s |
| **Version 0.11: Gemma, reasoning (default)** | **51 of 54** | 21 s |
| Version 0.11: Bolt, no reasoning | 37 of 54 | 14 s |
| Version 0.11: Bolt, reasoning | 37 of 54 | 57 s |

Bolt was weakest at answering questions (5 and 6 of 12, against 12 of 12), partly because long notes don't fit in its context. The times say little about a phone's GPU. The machine also had too little memory for Bolt, which slowed it down. The prompts were written for Gemma, which favours it.

Earlier, on the first step alone, with thinking off and no tools:

| Model | Kind of request right | Notes that belong together: found, wrongly joined |
|---|---|---|
| Gemma 4 E4B | 74 of 76 | 16 of 23, 0 wrong |
| Nemotron 3.5 Bolt E4B | 68 of 76 | 19 of 23, 7 wrong |
| Nemotron-4-Mini-Hindi-4B, for which there is no LiteRT-LM file | 18 of 76 | 2 of 23, 4 wrong |

While the model loads, the app can be used: writing, speaking, taking photos, reading notes and answering cards all work. A message sent early is stored at once and shows *Loading the model…* until its turn comes. For some seconds of the load, the model keeps the GPU so busy that the screen stands still. LiteRT-LM has a setting for a lower GPU priority, but its Kotlin API does not offer it yet. Version 0.23 drew the screen with the CPU instead, but then the menu closed the app on the phone.

The model stays in memory while you use other apps, so the app is usually ready when you come back. A silent notification makes that more likely, and its button *Free the memory* gives the memory back. If Android needs the memory badly, it still closes the app, and the model then loads again when you open it. The app also loads it again after about 40 conversations, because the runtime does not give back all of their memory. The time taken by the last reply is in the chat screen's menu, and runtime statistics are in logcat under `GemmaEngine`.

## Privacy

Internet access is used only for the model downloads, for updates when you check for them, and for YouTube if you connect it. If you connect a calendar that is in a Google account, Google gets the title, time and place of each entry through Android's own syncing, and nothing else from your notes. Recorded sound is never sent anywhere. It is stored only if you choose to keep the recording. Notes in a vault go wherever Obsidian syncs them. For notes kept in the app, cloud backup is off. If you move to a new phone with a direct transfer, Android may copy those notes, the chat, the instructions and the recordings to it. **Export** in the notes list shares the text of all notes, without the recordings. Uninstalling the app deletes the instructions, the chat, the models and any notes still in the app, but nothing in the vault.

## License

The code is under the [MIT License](LICENSE). This does not cover the Gemma model, which the app downloads separately under its own terms, or the libraries the app uses. The Gradle wrapper files (`gradlew`, `gradlew.bat`, `gradle/wrapper/`) are under the Apache License 2.0.
