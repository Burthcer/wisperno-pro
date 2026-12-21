# Wisperno Pro: advanced details

This page is for people who want to know how Wisperno Pro works, how fast it is, and how to build it. You never need any of it to use the app. Back to the [README](README.md).

## How it works

1. **Listen.** The microphone is opened only while a dictation runs.
2. **Transcribe.** `faster-whisper large-v3-turbo` (CTranslate2, CUDA, int8/fp16) turns speech into text on your GPU.
3. **Clean up.** Either an instant rule-based formatter (no AI, well under a second) or a small local language model removes fillers, resolves self-corrections and formats lists.
4. **Type.** The result is pasted into the active app with that app's style (chat apps drop the final period, code editors skip the trailing space). After the models are on disk the app makes **zero** network calls.

## Writing features in detail

- **Two cleanup engines, chosen per trigger.** Instant *Direct Dictation* (rules only) and *Smart Cleanup* (the local language model: grammar, fillers, "no wait" corrections, lists). Short, already-clean utterances skip the AI so they stay instant.
- **Tap to toggle, hold to talk, or the pill**, plus an optional auto-stop after a silence you choose (off by default: recording stops when you stop it).
- **Per-app styles** for chat apps, editors and terminals, extendable with your own apps.
- **Paragraphs from pauses and from topics.** A pause of about 1.3 s starts a new paragraph. A minute of unbroken speech is split where the topic changes (a transition like "Also," or "Finally," helps, as does a change of vocabulary). No words are changed or dropped, and it never happens in chat apps, editors or terminals.
- **Spoken domains and lists.** "visit dev dot to slash janedoe" types `dev.to/janedoe`. "Question one ... Question two ..." (or "first ... second ...", even across pauses) becomes a numbered list, with `?` on question items.
- **Cut spoken padding.** Drops empty phrases like "and yeah", "so yeah" and ", I guess," while never touching answers or opinions ("yeah, I can do that"). Skipped automatically if it would delete more than 40% of the words. The raw transcript stays in History.
- **Profanity filter**, three modes (Settings > Writing): *Allow* (verbatim, the default), *Censor* (`f***`), *Remove*. It matches whole words (so `class`, `assess` and `Scunthorpe` are safe), covers inflections and compounds, and restores words the speech model itself masked as `f**king`, `f#cking` or `f-ing`. In *Allow* mode a safety net also catches the cleanup AI quietly dropping a swear word. Tone transforms always remove swear words.
- **Retractions ("scratch that")**, opt-in. When a sentence *starts* with a retraction phrase (scratch that, no wait, wait no, ignore that, delete that, start over, and "no, no" / "actually no" / "never mind" only when punctuated), the sentence before it is dropped. Rule-based on purpose: a small AI deciding what you "meant" can silently delete real content.
- **When a dictation comes out wrong.** The last 3 recordings are kept (0, 3, 5 or 10 in Settings; older ones are deleted automatically; audio never leaves your PC). *Re-transcribe* in History re-runs one with a slower, more careful method (no voice-activity trimming, wider search, retries at higher temperature) and puts the result on your clipboard. The raw transcript is always available under *Show Raw Transcript*.
- **Transforms.** Polish, Prompt Engineer, Detailed Code Fix Prompt, Grammar Correct, AI Relay and four tones (Polite, Professional, Casual, Concise), plus your own prompts. The wand rewrites the selected text in one call; if the answer is unusable (empty, a reply instead of a rewrite, a loop) the original is kept and the pill says there was nothing to change.
- **Start/stop sounds** (Settings > Sounds): seven synthesized presets, or your own `.wav` (up to 3 seconds and 1 MB, at most 12). Windows keeps a per-program volume and can remember Wisperno at 0; the app restores its own volume at start-up and before each sound.
- **Rich lists.** When the text has a list and the target is a browser or a rich Electron editor, the clipboard also carries an HTML copy (`src/rich_paste.py`), so lists paste as real lists; Word, Outlook, editors and terminals get plain text.
- **Your own adapter (optional).** `llm.lora_path` in `config.yaml` points at a LoRA adapter in GGUF form. If the file exists it is loaded on top of the model and Auto-clean runs without its built-in examples. Nothing ships with one.
- **Keyboard and clipboard handling.** Text is injected with a scan-code `Ctrl+V` after the clipboard is written and verified, with fallbacks, and your previous clipboard can be restored.

## Measured performance

Measured on the target hardware (RTX 4070 Laptop GPU, 8 GB) with `tests/benchmark_models.py` and `tests/test_startup_time.py`, which ship in this repo so you can reproduce it. Full write-up: [BENCHMARKS.md](BENCHMARKS.md).

**The cleanup model (v1.8):**

| Preset | Model | GPU memory (with Whisper) | System RAM | Decode speed | 90-word dictation |
|---|---|---|---|---|---|
| **Smart** | Qwen3-4B-Instruct-2507 Q4_K_M | 4,150 MB | 2,924 MB | 61.5 tok/s | 0.95 s |

Measured 2026-12-05 on an RTX 4070 Laptop GPU (8 GB). On a private set of 60 real dictations, a normal dictation of up
to 60 words was cleaned in 0.7 s (median, 0.95 s at the 90th percentile). The 1.5B and 3B models used before v1.8 left
the text further from a human edit than the raw transcript and caught 2 of 19 spoken lists, which is why they were
retired.

**The speech model:** `faster-whisper large-v3-turbo` (int8_float16) loads in about 3-5 s on a cold start. A real 9.75-second spoken sample was transcribed in 0.945 s (real-time factor 0.097, about 10x faster than speaking), word for word. A typical end-of-speech-to-typed-text time on the dashboard is 1-3 seconds including cleanup.

The VRAM column is whole-GPU use during the benchmark (Whisper + language model + Windows and any other app on the GPU). System Usage shows the app's own share. Both presets stay under 4 GB of GPU memory.

**About the memory numbers in the app.** *Graphics memory* matches Task Manager's "Dedicated GPU memory". *Memory (RAM)* shows the app's **private** memory (what Task Manager shows), typically under 1 GB; Windows can also list about 3 GB more of memory-mapped model files in the process's working set, which is shared, file-backed and reclaimable, and is not counted.

## How it compares

| | Cloud dictation apps | Local Whisper `large-v3` | Wisperno Pro |
|---|---|---|---|
| Where audio is processed | The provider's servers | On your PC | On your PC |
| Works with no internet | No | Yes | Yes |
| Speech model | A cloud model | Full `large-v3` (about 10 GB of VRAM to run comfortably) | `large-v3-turbo`, about 7x faster decoding, 4 GB+ is enough |
| Cleanup | A cloud LLM | None | A local 4B model (Qwen3), or instant rules |
| Per-app styles, transforms, dictionary, snippets | Varies | None | Built in |

## Engineering notes

- **Slim installer.** The app no longer bundles PyTorch. It ships only the three NVIDIA CUDA libraries it actually loads (`cublas64_12`, `cublasLt64_12`, `cudart64_12`), which took the installer from 7.9 GB to 4.9 GB. A transcript of the same audio was compared between the full and the slim library set and was identical, including word timings and confidences.
- **Installer.** Inno Setup with disk spanning (one small `.exe` plus three `.bin` parts), an in-place upgrade that removes the old PyTorch folders, and a per-user install under `%LOCALAPPDATA%`. Builds keep only the newest two versions in `Final App`.
- **Resilient pill.** Every dictation ends in a final state even on errors, dictations finished while busy are queued instead of dropped, and a 90-second watchdog resets a pill that ever sticks.
- **Paste check.** After a dictation, Windows UI Automation tells whether the focused element can take text. It leans toward "yes" and raises the card only for elements that clearly cannot (buttons, lists, a page with nothing focused). `WispernoPro.exe --probe-focus` logs what it sees.

## Build from source

```
git clone https://github.com/Burthcer/wisperno-pro.git
cd wisperno-pro
py -3.12 -m venv .venv
.venv\Scripts\pip install -r requirements.txt
.venv\Scripts\python download_models.py
.venv\Scripts\python main.py
```

`requirements.txt` pins `torch` 2.6.0 from the CUDA 12.4 index only so its CUDA DLLs can be found and copied into the installer; the running app never imports PyTorch.

```
python build_exe.py                         # the app, into "Final App\v<version>"
python scripts\build_installer.py           # the installer (also prunes old versions)
python tests\run_all.py                     # every test, against a throw-away %APPDATA%
python scripts\capture_readme_screenshots.py   # regenerate the screenshots above (made-up demo data only)
```

Always run the full test suite through `tests/run_all.py`: several tests open the real history database, and it points them at a temporary folder so your data is never touched.

## Release history

| Version | Highlights |
|---|---|
| **1.13.2** | Re-transcribe no longer crashes ("maximum recursion depth exceeded") on long text with no sentence ends, and a phrase the speech model loops on is cut back to two copies. |
| **1.9 - 1.13** | Android app (voice keyboard, floating bubble, widgets, history, transforms), the PC app's Phone page, pairing by QR over Tailscale with end-to-end encryption, and fixes to transforms and the swearing setting. |
| **1.8.4** | The pill painted only once the event loop started, after the dashboard was built (~3-10 s under import contention), so the see-through window showed as a black box: it now paints right after it is created, and engine start and the dashboard are queued on the running loop. Measured with a screen-capture check: 125-169 black frames per launch down to 0. The GPU probe (imports CTranslate2 and starts CUDA) moved after the mic and hotkeys. History redraws whenever the dashboard is on screen and not minimized, not only when it is the active window (a page of cards takes ~0.2 s since 1.8.2). |
| **1.8.3** | Startup brings the mic, injector and hotkeys up before the models, so dictation starts ~1 s after the pill instead of after everything (a dictation made during loading is queued and runs from the GUI thread once `engines_ready` fires; the pill's idle state is never sent over a live recording). Whisper and the LLM load on two threads (the LLM's ~2 s now hides behind Whisper's ~5 s), and the warm-up is skipped when a real dictation is already waiting. Steady-state dictation and graphics memory (4.2 GB) are unchanged. |
| **1.8.2** | History builds 15 cards at a time (more as you scroll) and styles them from one list-level style sheet instead of ~9 per-widget sheets per card. Measured on a real 200-entry history: opening, filtering or searching went from 6-7 s of frozen UI to ~0.2 s. Search waits for a 200 ms pause in typing. |
| **1.8.1** | The GUI thread no longer waits on the audio driver (the mic is opened and closed on its own thread: ~0.6 s / ~0.25 s on a Realtek array) or on History (it rebuilt 200 cards twice per dictation, 1-3 s each; now only when the dashboard is the active window). System Usage stops polling the GPU while hidden. Measured with a stall watchdog: 2-6 s freezes per dictation down to under 0.2 s. The pill's input mask keeps covering the last-painted frame, so a shrinking capsule is never clipped. The paste check treats a focused list item or button with read-only text as "no text box". Graphics memory measured flat at 4.2 GB over 16 dictations (no leak). |
| **1.8.0** | **Auto-clean** (src/clean_prompt.py): every dictation gets a light editor's pass and is laid out the way it was spoken (bullets, numbered answers, paragraphs). One engine, Qwen3 4B (Turbo, Standard and the Llama fallback retired; the installer removes their files). The wand has its own rewrite path and reports "select text first" / "nothing to change". The pill is a fixed-size window with an input mask (no flicker or clipped edges, clicks pass through the clear area, a press with a small wobble still counts as a click). The no-text-box card no longer fires for apps that expose their editor as a Pane, and closes on press. Recording no longer auto-stops after silence by default. Smart tidy removed (Auto-clean covers it). Lists paste as real lists in browsers and rich editors (HTML clipboard). New look: ink, cobalt, periwinkle and lime, with comic-panel touches (title markers, ink-edged cards and overlays). |
| **1.7.1** | Fixed the app silently losing its language model: the "previous launch did not finish" recovery switched to the Standard engine even when that model was not installed, so every transform and Smart tidy did nothing and the graphics-memory gauge showed only Whisper. Recovery now switches only to an engine whose model file exists, and the loader falls back to any installed model. |
| **1.7.0** | **Smart tidy**: on long dictations the local model deletes false starts, repeated ideas and thinking-out-loud; it may only delete, and its answer is checked word by word (kept in order, numbers/names/swear words protected, never more than 45% removed), otherwise your text is kept. Tone and style rewrites (Polite, Professional, Casual, Concise, Emojify, also the Alt+V window) fixed: a fidelity guard used to discard any rewrite that dropped a swear word and paste the original back; the guard no longer applies to rewrites, swear words become neutral wording first, a near-identical result is retried, and the Alt+V styles share the Transforms-hub prompts. Pages and Settings tabs fade and glide in. Builds also delete the duplicate `dist`/`build` folders. |
| **1.6.x** | The pill's wand transforms **selected text** (the arrow chooses the transform); dictation is no longer rewritten unless you turn that on. The paste card scrolls and clears itself. Closing the window now quits by default. The app's memory figure now shows the app's *own* memory, as Task Manager counts it. A refreshed README with screenshots of every feature. |
| **1.5.x** | Start/stop **sounds fixed** (Windows can mute a program's volume silently). Four tone transforms. Icon buttons with a "Copied!" confirmation. The "no text field" paste card with accurate detection in browsers. Launching the app again opens its dashboard. Swear words the speech model hides as `f-ing` are restored. A graphics-memory gauge that never reads zero. |
| **1.4.0** | Bigger pill buttons, "Cut spoken padding" setting. |
| **1.3.0** | Pill transform menu, sound picker, automatic paragraphs by topic, deletable disk space, installer shrunk from 7.9 GB to 4.9 GB. |
| 1.1.0 - 1.0.0 | Dashboard polish, System Usage, new logo, draggable pill with live waveform, Re-transcribe. |

## Credits and third-party models

Speech recognition: [`faster-whisper`](https://github.com/SYSTRAN/faster-whisper) with the `large-v3-turbo` weights. Cleanup: `Qwen3-4B-Instruct-2507` (Apache-2.0), run through `llama-cpp-python`. UI: PySide6 (Qt). Fonts: Inter Tight and JetBrains Mono (bundled). See [LICENSE](LICENSE); the model licenses apply to the model files.

## License

Wisperno's own code is [MIT](LICENSE). Third-party models and libraries keep their own licenses.
