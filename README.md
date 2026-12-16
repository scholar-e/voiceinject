# VoiceInject

A Minecraft Fabric mod that converts microphone input to text and sends it to chat.

VoiceInject settings open automatically when Minecraft reaches its first screen after startup. The settings menu includes microphone selection and a **Configure keybinds** button. Press **O** in a world to reopen VoiceInject settings later and choose **Hold** or **Tap** mode. Settings are saved in `config/voiceinject.json`.

- **Hold:** hold **V** to record and release it to recognize and send.
- **Tap:** press **V** to start recording, then **V** to stop and preview. Press **B** to cycle through up to ten distinct predictions and a final **Discard message** option. Press **V** to confirm the selection; confirming Discard sends nothing.
- A red microphone indicator appears while recording. Previewing does not open chat or capture movement/combat controls. Opening settings cancels the current recording or preview.

On Linux, microphone capture uses PulseAudio/PipeWire and the selected source; other systems use Java Sound. The microphone opens when recording starts and closes when recording stops. Recordings are capped at 30 seconds.

The settings menu offers three local recognition models and shows each one's download size, disk size, memory use, and download progress:

| Model | Download | Disk | Memory |
|-------|----------|------|--------|
| Small | 41 MB | 71 MB | about 160 MB |
| **Lgraph** (default) | 131 MB | 214 MB | about 410 MB |
| Full 0.22 | 1.9 GB | 636 MB | about 660 MB |

Full 0.22 is unpacked without its `rescore` and `rnnlm` folders, which would raise its memory use to about 5 GB (7.4 GB peak). Each download is checked against a pinned SHA-256 before it is installed. A model downloads after you agree to it, switches without restarting Minecraft, and is unloaded from memory when you leave a world. Tap predictions appear both above the hotbar and in system chat.

If another mod, such as a voice chat mod's push-to-talk, uses the same key as a VoiceInject action, VoiceInject ignores that key and says so until you rebind one of them in Controls.

Build with Java 25: `bash gradlew build`.

## Hot commands

Open **O → Hot commands** to save up to five hot commands. Click a slot to edit it in a multi-line box and press **Done**; leave a slot blank to remove it. On the list, **Save** applies changes, while **Cancel** or Escape discards edits.

- **C** cycles through saved commands and **Normal chat**, without sending anything. Selection resets on disconnect or opening settings.
- For voice messages, save `/msg Alex {text}`. Record as usual and the recognized words replace `{text}`. A command without `{text}`, such as `/msg Alex`, acts as a prefix when recording speech. Tap previews show the full command before confirmation.
- Put each command on its own line to run up to ten commands of any kind from one hot command, for example `/msg Alex {text}` and `/msg Sam {text}` on two lines, or `/home` then `/msg Alex {text}`. One recording fills `{text}` in every line that has it; if none has it, the speech is appended to the last line. H sends every line in order. The first command goes out right away and each one after it waits a random 0.5 to 0.6 seconds, which keeps ten commands well under vanilla's spam kick. Nothing is sent if any one command would exceed 256 characters.
- **H** sends the selected command exactly as saved, for shortcuts such as `/home`. Commands containing `{text}` require a voice recording instead. H is ignored during recording, transcription, or prediction review.
- VoiceInject tracks vanilla's chat spam counter and refuses a send that could get you kicked, asking you to wait a few seconds instead.
- Choose **Normal chat** with C to stop prefixing voice messages. Keybinds are configurable in Controls. Messages over 256 characters are rejected.
