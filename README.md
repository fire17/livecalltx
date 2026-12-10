# LiveCallTX

An Android call-transcription lab (`com.fire17.livecalltx`, Android 10+).
**Physical-phone behavior and real-call transcription are not proven. Initial CI compilation and 38 JVM
tests passed. The signed v0.1.1 artifact also installed/launched in an isolated API35 emulator, where the
synthetic Demo text was observed through the UI hierarchy; secure-window screenshots did not prove visual
layout. These results do not prove the new v0.1.2 patch. See each Actions run for fresh build evidence.**

## v0.3.1: live transcription on real calls

Every call (regular or app) starts by itself and fills the call screen like the demo: each side gets its own live
transcription session on the pinned APIPlan route (TLS, one host, pinned certificate chain). Only one capture runs at a
time; every screen views that one. The APIPlan key arrives as an envelope sealed for this phone's hardware-held key,
verified against a compiled-in sender pin, and is stored only after the person taps לקבל. No raw key crosses the
Genie Link. Enrollment stays off.

## v0.3.1: "לא בשיחה הזו"

The call screen and the call notification have a "לא בשיחה הזו" button: capture stops for this call only and the
next call starts by itself again. The main screen has the global auto-start switch. The unused "never" number list
was removed. Transcription stays off (release gate unchanged).

## v0.3.0: starts by itself on every call

A visible foreground service watches for calls (phone-state callback + audio mode; no dialer role, no phone numbers)
and starts the Shizuku capture on every regular or app call, with a live call screen: "הצד השני" and "אני", each with
its own level meter and bubble stream. Transcription is wired per side to the pinned APIPlan route but the release
gate is OFF: bubbles show "תמלול ממתין לאישור", no socket opens, nothing leaves the phone.

## v0.2.1: every call type (regular calls, WhatsApp and other app calls)

Like upstream ShizuCallRecorder, the app checks the phone's audio mode when capture starts. Regular calls use
`VOICE_UPLINK` (me) + `VOICE_DOWNLINK` (far side). App calls (VoIP: WhatsApp etc., Android 14+) use upstream's VoIP
plan: `VOICE_COMMUNICATION` (me) + a playback-capture AudioPolicy (far side). The shell service accepts only these
two plans. It starts the VoIP one only while the phone is in a VoIP call, and stops it within 250 ms of that call
ending, so media playback is never captured outside a call. The visualizer shows which kind was detected.
**Not proven on a real phone yet.** Details and divergences: `NOTICE`.

## v0.2.0: Shizuku call-audio capture (fork of ShizuCallRecorder)

**This software is a fork of ShizuCallRecorder, available at https://github.com/kitsumed/ShizuCallRecorder.**
FORK notice: LiveCallTX contains a modified copy of ShizuCallRecorder's capture code (commit
`0205f73d92d91db3bc3572906e1899e717d7807d`) and is therefore licensed **GNU GPL v3 or later with the Section 7
terms** in `LICENSE`. It is not the original app. The copied files, every change and the reasons are in `NOTICE`.

With Shizuku running, the visualizer binds a shell-uid service (upstream's ShellService) that opens
`VOICE_UPLINK` (me) and `VOICE_DOWNLINK` (far side) and streams each side's raw 16 kHz PCM back to the app over a
pipe as separate tagged frames: two meters, GREEN. Without Shizuku the v0.1.6 app-only path runs (YELLOW).
Audio stays in memory: nothing is recorded, logged or sent; `REAL_AUDIO_NETWORK_ENABLED` stays `false`.
**Not proven on a real phone yet.**

## v0.1.2: manual key + explicit NO-AUDIO connection check

Tap **Demo** for a synthetic Hebrew conversation, word-by-word through the native event parser and chat UI.
Demo uses no microphone, enrollment or network. **Real audio capture/streaming and key enrollment remain
hard-disabled** in `ReleaseGate.kt`; Settings cannot override either gate. Changing those gates requires a
reviewed source change and explicit owner approval. Call detection never starts transcription.

Settings now offers an initially empty, masked **APIPlan key** field. Type or use Android's native,
user-initiated paste; the app never reads/writes the clipboard. Save explicitly to Android Keystore
AES-GCM device storage. The field is cleared after success, excluded from autofill and saved Activity
state, and never filled from storage. A new key replaces the previous key only on Save. Blank input
preserves a saved key only while the host is unchanged. A changed host clears the old key **before** its
config becomes active; host/key/config validation happens before any destructive change. A new key with
an empty host is rejected without changing existing settings. **הסר מפתח מהמכשיר** explicitly removes it.
“מפתח שמור במכשיר” means stored locally, not authenticated or connected.

After saving, tap **בדוק חיבור בלי שמע** to check the **saved** host/model/key. Opening Settings and saving
never start network activity. This separate helper opens only APIPlan's TLS transcription WebSocket,
authenticates using the upgrade Bearer header, waits for `ready`, sends only `{"type":"stop"}` as text,
and closes. It never creates a recorder or sends binary/PCM/audio-buffer messages; no Live 1.1, tools or
agent handoff is involved. Guarded inbound tool/response/handoff protocol aborts the check. The check
has 8-second connect/read timeouts, a 15-second overall deadline, a 32-event limit, no retries and explicit
cancellation; Activity destruction cancels it and late results are ignored. HTTP refusal output is status
only; no server error text, URL or credential is displayed. The session may count toward APIPlan usage;
APIPlan documents server-side silence padding on `stop` (the app sends no audio).

A successful check means **connection/session accepted; no audio sent by this app**. It does **not** prove
transcription, real calls, speaker separation, requested model availability, or actual **Realtime 2.1
selection by the host**. APIPlan may ignore `rt`. This patch has not been device/network tested; new JVM
tests are authored, not claimed passed until CI runs. No local Gradle build or real credential was used.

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
- `secure/`: Android Keystore AES-GCM device storage and pure manual-key binding decisions. Native masked
  manual input is supported; no stored-key display or QR. The future enrollment implementation uses
  `POST /v1/keys/enroll`, but enrollment remains disabled. Removing a key keeps the install ID.

Settings accepts a TLS APIPlan **host only**, transcription model (default `gpt-4o-transcribe`) and realtime
model (default `gpt-realtime-2.1`). Blank realtime model omits `rt` completely. The server may ignore `rt`;
no fallback is represented as a successful 2.1 proof. APIPlan currently documents interim bursts after pauses,
not guaranteed word-by-word delivery. No app-specific key or endpoint is bundled.

## Privacy and consent

No raw audio or transcript files, logs, analytics, programmatic clipboard handling, or WebView network access.
Transcript rows exist only in bounded process memory; screenshots/recents are protected. The user-entered key
appears only in the native masked input before saving; stored keys are never redisplayed. No APIPlan key enters
BuildConfig, repo/CI secrets, JS, logs, intents or error text. Future enabled streaming sends audio to the configured APIPlan host and its
upstream provider, whose retention terms must be reviewed. On-screen reminder: “אל תשכח לומר שהשיחה מתומללת
ע״י AI”. **The owner says the notice himself**; no spoken announcement is implemented. A reminder does not
prove the other caller knows or consents.

## CI / signing

`apk.yml` assembles **signed release** only (`-x test -x lint`), using one owner-approved app-only signer
restored from GitHub Secrets outside the checkout. No API/provider credential enters CI. The build fails
closed if signing secrets are missing; there is no unsigned-delivery fallback. Before upload, CI verifies
the APK signature, exact signer certificate, package `com.fire17.livecalltx`, version name/code and the
source-level offline gates; it rejects CAPTURE_AUDIO_OUTPUT. Artifacts contain only the APK, SHA256 and
public build/signature/package evidence. Temporary keystore material is removed even on failure.

`tests.yml` separately runs release JUnit4 tests and non-aborting release lint, uploading only reports;
it cannot block the APK workflow and receives no signing secrets. No local Gradle builds. Unsigned
artifacts stay in CI and are not offered as phone installation attachments. A valid signature is necessary
for installation, but is not proof of successful device installation or runtime behavior.

Stable signing certificate SHA256:
`9bcd7273b81195a51ef8db27977249f70d0f65a41ec5b38791802e4ea9d0401a`.
Do not rotate it for a repeated approval or failed build. Never advise uninstall/reset without diagnosing
the installed package/signer and obtaining the owner's choice.

## Remaining scope

Becoming the default phone/dialer app, Genie pairing, Live 1.1 pairing/delegation, device-bound provider-key
delivery, real two-sided call capture, correct speaker attribution and actual live word latency remain
unimplemented or unproven. Default-dialer status would not itself prove privileged raw call-audio access.
The offline prototype and CI tests are an incremental milestone, not fulfillment of the real-call goal.

Source provenance: Gradle wrapper/build skeleton and immediate capture pattern from CallREC live-call-pilot;
call state machine/tests, PCM/FIR, socket and speaker route pattern from CallREC; chat folding/layout from
NewLive's source assets. Only source/template files were copied; no private bridge or credential stores used.
