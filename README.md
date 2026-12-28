# VoiceInject

An open source Minecraft Fabric mod that converts microphone input to text and sends it to chat without interrupting actions. Especially useful for sending team messages on the fly.


- **Hold:** hold **V** to record and release it to recognize and send.
- **Tap:** press **V** to start recording, then **V** to stop and preview. Press **B** to cycle through up to ten distinct predictions and a final **Discard message** option. Press **V** to confirm the selection; confirming Discard sends nothing.

![Tap Mode: Demonstration of Multi-line wrapping in predictions. Commands show on separate lines when viewing tap mode predictions.](https://cdn.modrinth.com/data/cached_images/da65f806e9060fb01916049cb2dff1782b54ec70.webp)

Sending coords to teammates while shifting/actively on the run/fighting is possible!
  ![Sentence Prediction 10th option, perfectly transcribed coords to send](https://cdn.modrinth.com/data/cached_images/8bc29c54e01b20a42047051beacec9991cf5862f.webp)
- A red microphone indicator appears while recording, and the words recognized so far appear live above the hotbar. Previewing does not open chat or capture movement/combat controls. Opening settings cancels the current recording or preview.


VoiceInject settings open automatically when Minecraft reaches its first screen after startup. The settings menu includes microphone selection and a **Configure keybinds** button. Press **O** in a world to reopen VoiceInject settings later and choose **Hold** or **Tap** mode. Settings are saved in `config/voiceinject.json`.

The settings menu offers three local recognition models: **Small** (40 MB), **Lgraph** (128 MB), and **Full 0.22** (1.8 GB). Lgraph is the default; Small is the lightest and fastest to download. The settings menu shows each model's strengths and costs under the model button. The selected model downloads on its first transcription and switches without restarting Minecraft. It loads in the background when you join a world or close settings, so the first recording does not wait for it, and it is freed when you leave the world. Full 0.22 uses the most memory (about 660 MB) but is the most accurate and, as installed, needs the least CPU: in testing it decoded speech about 12x faster than real time, against about 3x for Lgraph, so it suits players with memory to spare. Tap predictions appear above the hotbar, and the first one is also copied to system chat.


## Hot commands

![Hot Commands Main Screen](https://cdn.modrinth.com/data/cached_images/77b9c1ef97de214963e641d01506b913c879c82d.webp)
The main Hot Commands screen shows 5 saveable slots for hot commands, and options to create or delete as many profiles as necessary. Profiles can be named, and hold can hold their own 5 hot commands.
![Hot Commands editing](https://cdn.modrinth.com/data/cached_images/e03b5b91dd62e406f107ab5140f6eb8db5502030.webp)

Open **O → Hot commands** to save up to five hot commands. Click a slot to edit it in a multi-line box and press **Done**; leave a slot blank to remove it. On the list, **Save** applies changes, while **Cancel** or Escape discards edits.

- **C** cycles through saved commands and **Normal chat**, without sending anything. Selection resets on disconnect or opening settings.
- For voice messages, save `/msg Alex {text}`. Record as usual and the recognized words replace `{text}`. A command without `{text}`, such as `/msg Alex`, acts as a prefix when recording speech. Tap previews show the full command before confirmation.
- Put each command on its own line to run up to ten commands of any kind from one hot command, for example `/msg Alex {text}` and `/msg Sam {text}` on two lines, or `/home` then `/msg Alex {text}`. One recording fills `{text}` in every line that has it; if none has it, the speech is appended to the last line. H sends every line in order. The first command goes out right away and each one after it waits a random delay, 0.5 to 0.8 seconds by default. The two delay sliders in the Hot commands menu change the range; under 0.5 seconds, anti-spam plugins are more likely to notice. Whatever the delay, a batch that would reach vanilla's spam kick is not sent. Nothing is sent if any one command would exceed 256 characters.
- ![Sending copies of private messages to multiple users (6 messages to me)](https://cdn.modrinth.com/data/cached_images/6b701d8237de6e6ffd0ee5a80060f4ce68e5aa69.webp)
- **H** sends the selected command exactly as saved, for shortcuts such as `/home`. Commands containing `{text}` require a voice recording instead. H is ignored during recording, transcription, or prediction review.
- `{pos}` fills in your block position as `x y z` when the command is sent, for example `/msg Alex I'm at {pos}`.
- Choose **Normal chat** with C to stop prefixing voice messages. Keybinds are configurable in Controls. Messages over 256 characters are rejected.


## Voice macros and replacements
Open **O → Voice macros** or **O → Replacements** and write one `phrase = value` per line.

- **Voice macros** run a command when a recording is only that phrase. With `home = /home`, saying just "home" sends `/home`, whatever hot command is selected; "go home" is sent as chat as usual. Tap previews show the command before you confirm.
- A macro with `{text}` takes the rest of what you say. With `message = /msg {text}` and the replacement `sam = Sam_123`, saying "message sam meet at spawn" sends `/msg Sam_123 meet at spawn`. A macro without `{text}` wins when you say exactly its phrase, then the longest matching phrase.
- **Speech sends**, on the Voice macros screen, limits what speech can do: **Everything** (default), **No open chat** (only macros, hot commands and DM replies; plain chat is not sent), or **Macros only**. A blocked prediction shows "Not sent" and confirming it sends nothing.
- **Replacements** swap spoken words for text in everything you say, ignoring case and matching whole words only. Use them for usernames the model can't spell, for example `alex = Alex_123`, so "tell alex hi" becomes "tell Alex_123 hi". They also apply inside hot commands such as `/msg Sam {text}`.


## Direct messages
**Temporarily disabled** in this version; the section below describes how it works when it returns.

VoiceInject groups private messages by player so you can follow several conversations at once.

- A panel at the right edge shows the three most recent conversations, each with its unread count and last two messages. By default it appears for ten seconds after a message; in **J → Settings** it can be set to always show or never show.
- **J** opens every conversation: pick a player on the left to read their history (scroll for older messages), type a reply and press Enter, or choose **Reply by voice** so your next recordings go to them. **Mute** ignores a player in VoiceInject, and **Close** removes a conversation.
- **C** cycles through your hot commands, then each conversation (shown as "DM to Player"), then **Normal chat**. `{reply}` in a hot command fills in the last player who messaged you, for example `/msg {reply} {text}`.
- History is kept until you leave the world, or saved between sessions in `config/voiceinject-dms.json` if you choose **History: Saved**. The reply command (`/msg {player} {text}` by default) can be changed for servers that use `/tell` or `/w`.
- Vanilla `/msg` works with no setup. Servers that use plugins send DMs as plain text in their own format. Common formats are recognized already; for others, open **J → Settings → Set up a DM format**, pick a DM you received, click the sender's name and then the first word of the message. VoiceInject builds a pattern, shows what it finds in your recent messages, and lets you edit it before saving.

## Contact Us (PLEASE, we want to hear from you)
Shoot me a DM on Discord (ghost_of_the_north) or leave an Issue on our Gitbub! We would love some reviews, and especially to hear about any issues.
Hell, ask us for a feature, as long as you promise you'll use it.

## Human vs AI Usage
Icons, messages, and logic are all human devised. AI was used for Fabric related syntax, and will be used to migrate across Minecraft versions. Speech to Text is not an "AI" technology.

## Technical nonsense
On Linux, microphone capture uses PulseAudio/PipeWire and the selected source; other systems use Java Sound. The microphone opens when recording starts and closes when recording stops. Recordings are capped at 30 seconds.

Build with Java 25: `bash gradlew build`.
