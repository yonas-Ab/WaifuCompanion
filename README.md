# Sae AI Companion — Unified Android Architecture

Unified Android application combining the **WaifuCompanion** Jetpack Compose + WebView shell, a modular native **Speech (`:speech`)** subsystem (designed for Sherpa-ONNX streaming Zipformer), and a dedicated **SaeCore (`:network`)** HTTP + WebSocket communication module.

## Module Architecture

```
SaeAICompanion/
├── app/                     # com.sae.waifucompanion — Compose shell, WebView, Hold-to-Talk UI, Floating Overlay
│   └── src/main/java/com/sae/waifucompanion/
│       ├── MainActivity.kt
│       ├── WaifuDisplayScreen.kt
│       ├── HoldToTalkPanel.kt
│       ├── SpeechModelsSection.kt
│       ├── ConnectionSettingsScreen.kt
│       ├── AdvancedSettingsScreen.kt
│       ├── WebConsoleLogScreen.kt
│       ├── FloatingWaifuService.kt
│       ├── ConsoleLogManager.kt
│       └── SettingsDataStore.kt
├── speech/                  # com.sae.speech — Isolated native STT subsystem
│   ├── libs/                # Drop sherpa-onnx-*.aar (or custom STT .aar/.jar) here
│   └── src/main/java/com/sae/speech/
│       ├── api/             # SpeechEngine, SpeechListener, EngineCapabilities, SpeechConfig, SpeechError
│       ├── audio/           # 16 kHz mono PCM16 AudioCaptureManager
│       ├── sherpa/          # SherpaOnnxSpeechEngine + SherpaOnnxEngineFactory
│       ├── engines/         # SpeechEngineRegistry (extensible adapter registry)
│       ├── models/          # ModelManager (SAF import, configurable URL download, validation, storage)
│       └── controller/      # SpeechController (single-engine lock, hold-to-talk, cancellation, dedup)
└── network/                 # com.sae.network — Isolated SaeCore HTTP + WebSocket client
    └── src/main/java/com/sae/network/
        ├── SaeCoreProtocol.kt
        └── SaeCoreClient.kt
```

## Key Features & Behavior

- **Hold-to-Talk Pipeline**:
  - Explicit `RECORD_AUDIO` permission request (WebView microphone auto-grant is disabled so native STT exclusively owns mic capture).
  - Press & hold starts 16 kHz mono audio streaming; partial transcripts stay local to Android; slide left/up or tap Cancel to abort without sending; release finalizes one transcript per turn with UUID deduplication.
  - Finalized transcripts are preserved locally in a pending queue with **Retry Send** if SaeCore is disconnected.
- **Floating Overlay Guards**:
  - `FloatingWaifuService` will **not** start unless the configured frontend port (`HOST:PORT`) is open and responding.
  - Entering the main app (`ON_START`) automatically closes any active floating overlay.
- **Custom Model Management & Modular STT Adapters**:
  - Import model folders or `.zip` packages via Android's Storage Access Framework (`OpenDocumentTree` / `OpenDocument`) or download `.zip` packages from configurable URLs into `filesDir/stt_models/`.
  - Staging validation verifies required files (`tokens.txt`, `encoder*.onnx`, `decoder*.onnx`, `joiner*.onnx` for Sherpa-ONNX) before activation and preserves the currently working model if validation fails.

## Bundling Sherpa-ONNX Runtime

Because `yonas-Ab/SaeSTT-Android` was not accessible in this workspace, `SherpaOnnxSpeechEngine` integrates via the verified `com.k2fsa.sherpa.onnx.OnlineRecognizer` contract:

1. Obtain `sherpa-onnx-<version>.aar` from your `SaeSTT-Android` project or the official `k2-fsa/sherpa-onnx` releases.
2. Place the `.aar` file in `speech/libs/`.
3. Rebuild with `./gradlew assembleDebug` — `speech/build.gradle.kts` automatically picks up `*.aar` and `*.jar` from `speech/libs/`.
4. Open **Settings -> Native Speech Engine & Models** in the app to import or download an English Zipformer model.

## SaeCore WebSocket Contract (`ws://HOST:9696/ws/session`)

Host (default `127.0.0.1`) and port (default `9696`) are configurable in **Connection -> SaeCore Backend**.

Client -> SaeCore:
- `{"type":"user_message","session_id":"<uuid>","message_id":"<uuid>","text":"...","timestamp":1730000000000}`
- `{"type":"cancel","session_id":"<uuid>","message_id":"<uuid>"}`

SaeCore -> Client:
- `{"type":"session_ack","session_id":"<uuid>"}`
- `{"type":"assistant_delta","message_id":"<uuid>","delta":"..."}`
- `{"type":"assistant_final","message_id":"<uuid>","text":"..."}`
- `{"type":"error","message_id":"<uuid>","error":"..."}`

Completed assistant replies are dispatched to the WebView frontend via `window.onSaeCoreResponse(detail)` and `window.dispatchEvent(new CustomEvent('sae:response', { detail }))`.

## Extending with New STT Engines or TTS

- **New STT Engine**: Implement `SpeechEngine` and `SpeechEngineFactory` in `:speech` (or an additional Gradle module) and register the factory with `SpeechEngineRegistry`.
- **Future TTS Integration**: Observe `SaeCoreClient.completedResponses` or `assistantTurn` to feed completed responses into a dedicated `:tts` module without coupling it to WebView or `:speech`.

## Building

```bash
./gradlew assembleDebug
```
