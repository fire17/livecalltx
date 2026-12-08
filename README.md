# LiveCallTX

An Android call-transcription lab (`com.fire17.livecalltx`, Android 10+).
**Not yet proven on a real call. No APK has been built or device-tested in this source-only pass.**

## Current release: offline only

Tap **Demo** for a synthetic Hebrew conversation, word-by-word through the native event parser and chat UI.
No microphone, enrollment, or network is used. The first APK has **hard-disabled real audio streaming and
key enrollment** in `ReleaseGate.kt`; Settings cannot override it. Changing that gate requires a reviewed
source change and explicit owner approval. No claim of working Realtime 2.1 or separated real-call speakers
is made. Native controls are opt-in per call, off by default; call detection never starts transcription.

## Architecture

- `audio/`: immediate mono AudioRecord, VOICE_RECOGNITION then MIC fallback (48/16 kHz), no added AEC/NS;
  discontinuity events, speakerphone routing, CallREC FIR resampling. A 24 kHz adapter is present for the
  upstream/documented format. Accessibility binding may allow concurrent capture; OEM silence is possible.
- `stt/`: dependency-free TLS RFC6455 client copied/adapted from CallREC. The **APIPlan** route expects
  **16 kHz PCM16 binary** frames; it resamples upstream to 24 kHz. Only client control text is `stop`, not
  `session.update`. `SessionConfig.transcriptionOnly()` asserts the intended upstream shape in unit tests,
  but cannot prove the server's actual configuration. APIPlan interims replace whole utterances; finals
  settle them. Raw provider delta/completed/failed parsing is retained/tested for a future adapter.
  Guarded response/function/tool/handoff events terminate the socket. No auto-reconnect, replay, or fallback.
- `stt/Speaker.kt`: default **unknown**. Opt-in calibrated RMS/spectral-tilt attribution is an **uncertain
  heuristic**, not diarization; overlaps cannot be separated. A disabled experimental VOICE_CALL probe hook
  is not proof of a far-end-only track and requests no privileged permission.
- `ui/`: local-only hardened WebView, stable item-ID bubbles inspired by NewLive, blue/right “אני”,
  gray/left “הצד השני”, streaming caret, and native capture/socket/accessibility status.
- `secure/`: Android Keystore AES-GCM device storage. Future explicit Connect enrolls via
  `POST /v1/keys/enroll`; response `key` goes directly to encrypted storage. No paste/QR/key display.
  Disconnect clears the key but keeps install ID; re-enrollment may receive 409 and need owner assistance.

Settings accepts a TLS APIPlan **host only**, transcription model (default `gpt-4o-transcribe`) and realtime
model (default `gpt-realtime-2.1`). Blank realtime model omits `rt` completely. The server may ignore `rt`;
no fallback is represented as a successful 2.1 proof. APIPlan currently documents interim bursts after pauses,
not guaranteed word-by-word delivery. No app-specific key or endpoint is bundled.

## Privacy and consent

No raw audio or transcript files, logs, analytics, clipboard handling, or WebView network access. Transcript
rows exist only in bounded process memory; screenshots/recents are protected. Key never enters BuildConfig,
repo/CI secrets, JS, logs, or UI. Future enabled streaming sends audio to the configured APIPlan host and its
upstream provider, whose retention terms must be reviewed. On-screen reminder: “אל תשכח לומר שהשיחה מתומללת
ע״י AI”. **The owner says the notice himself**; no spoken announcement is implemented. A reminder does not
prove the other caller knows or consents.

## CI / signing

`apk.yml` assembles **unsigned release** only (`-x test -x lint`), rejects CAPTURE_AUDIO_OUTPUT in the
resulting APK, and uploads only `livecalltx-<short sha>-unsigned.apk` plus SHA256. This artifact cannot be
installed until signed. `tests.yml` separately runs release JUnit4 tests and non-aborting release lint,
uploading only reports; it cannot block the APK workflow. No local Gradle builds. CI does not generate a
debug signing key. A stable-signing hook is inactive pending explicit approval to create this app's own
signing key. No signing key has been generated here.

Source provenance: Gradle wrapper/build skeleton and immediate capture pattern from CallREC live-call-pilot;
call state machine/tests, PCM/FIR, socket and speaker route pattern from CallREC; chat folding/layout from
NewLive's source assets. Only source/template files were copied; no private bridge or credential stores used.
