# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

`AGENTS.md` is the authoritative agent guide for this repo and covers most of
what you need. Read it first. This file adds the operational detail that is
easy to get wrong: toolchain reality on a fresh box, the command surface, and
the architecture that only becomes clear after reading several large files.

## What this is

A voice-only Android keyboard. Zero keys: tap mic → record → transcribe via
Gemini → `commitText` into the focused field. Kotlin, one Gradle module
(`:app`), namespace `com.voiceime`, minSdk 26 / targetSdk 34.

## Toolchain: assume the build will not run yet

JDK **17** is mandatory (Kotlin 2.2.21, AGP 8.11.1, Gradle 8.13 wrapper). AGP
8.11 does not run on a newer JDK.

Before blaming the code for a build failure, check:

```bash
java -version                                    # must be 17, not 21/25
echo "${ANDROID_HOME:-unset}"                    # must point at an SDK with platform-35
```

On a host with only JDK 25 and no Android SDK, **nothing will build** —
`./gradlew` fails during configuration, before compiling a single file. That
is an environment failure, not a code failure. Provision JDK 17 +
`platforms;android-35` + `build-tools;35.0.0` first, or use CI.

`docs/testing-local-ci.md` documents one specific studio machine's toolchain
(`/teamspace/studios/this_studio/.android-toolchain/` plus a Gradle proxy on
`127.0.0.1:18104`). That path will not exist on other boxes — treat it as an
example of the env vars to export, not a portable setup, and don't chase a
proxy that isn't there.

## Commands

```bash
make check                                                     # docs gate; needs no JDK
python3 tools/check_docs.py                                    # same gate, directly
./gradlew :app:testDebugUnitTest --stacktrace                  # CI-parity test command
./gradlew :app:testDebugUnitTest --tests "com.voiceime.LlmClientTest" --stacktrace
./gradlew :app:testDebugUnitTest --tests "com.voiceime.ClipboardPolicyTest.someTest"
./gradlew assembleDebug                                        # -> app/build/outputs/apk/debug/app-debug.apk
```

CI (`.github/workflows/android.yml`, `release.yml`) runs exactly
`testDebugUnitTest` then `assembleDebug` on JDK 17. There is no lint, detekt,
or ktlint config — don't add steps that assume one. There is no
`src/androidTest` and no emulator; don't add device-dependent CI.

Results are XML: `app/build/test-results/testDebugUnitTest/TEST-*.xml`.
Each is a `<testsuite tests="N" failures="F" errors="E">` — green iff
`failures="0" errors="0"`.

### What a local `make check` does and does not prove

`make check` runs **only the docs gate** (`tools/check_docs.py`). It does not compile
Kotlin and does not link resources. On this machine — JDK 25, no Android SDK — nothing
under `app/` can be built at all, so a green `make check` means *the documents are
consistent*, not *the app compiles*.

Two things are therefore unproven locally and must be caught before pushing:

- **Kotlin compilation.** `NodalPlateView` and every edit to `VoiceImeService`.
- **Resource linking.** Grep every `R.color.` / `R.id.` / `R.string.` against the XML that
  defines it, and check for duplicate `name=` in any colour file you touched — `aapt2`
  rejects duplicates, and a missing resource is only a compile error. Neither is visible
  in an editor.

**GitHub CI is the authority for the app**: `.github/workflows/android.yml` runs
`testDebugUnitTest` then `assembleDebug` on JDK 17 with `platforms;android-35`, and
`release.yml` will not publish a tag whose version does not match. See ADR 0005 and
LEARNINGS 5-6 — three resource-level defects in the NODAL change were found by grep and
reading, because CI was the first place they could have failed.

`assembleRelease` reads `VOICEIME_KEYSTORE_FILE`, `VOICEIME_STORE_PASSWORD`,
`VOICEIME_KEY_ALIAS`, `VOICEIME_KEY_PASSWORD`. Without them it silently falls
back to the debug keystore, so a local release build proves nothing — verify
through CI only.

## Architecture: what reading one file won't tell you

### Two input surfaces, one core

`VoiceImeService` (the `InputMethodService` keyboard) and
`FloatingMicAccessibilityService` (an optional draggable AccessibilityService
overlay) are peers. They share `AudioRecorder`, `SettingsStore`, `LlmClient`,
and `ClipboardStore`; neither owns the other. A change to transcription,
recording, or key rotation must hold for both. Only the floating service needs
Accessibility permission, and it must reject password fields and its own
package before retaining a target editor.

The floating path resolves editors across Compose, WebView/`contenteditable`,
split-screen, freeform windows, DeX, and Bubbles — that is what
`FloatingEditorResolver` (832 lines) is for. Don't simplify it to a single
`findFocus()` call.

### Transport routing is a model-name heuristic

`GeminiTransports.kt` picks one of three transports per request:

| Condition | Transport |
| --- | --- |
| `requiresLive(model)` — the `gemini-3.5-transcribe-live` exact name, or a name containing `-live`, `live-preview`, `native-audio`, `-dialog` | `BidiGenerateContent` WebSocket via `LiveSocket` |
| `isInteractionsModel(model)` — exact allowlist, currently only `gemini-3.5-transcribe` | Interactions API |
| everything else | REST `POST {base}/models/{model}:generateContent` with inline base64 WAV |

There is **runtime fallback on transport mismatch**: `isLiveOnlyError` (HTTP
400 telling you to use the Live API) and `isDevInstructionError` (HTTP 400
rejecting a system instruction) both re-route the request. When adding support
for a new model, keep it consistent with this routing rather than bolting on a
fourth path.

### Live transcripts need two guards, not one

`LiveSocket` streams partial results. `LiveSessionGuard` handles session
lifecycle/session-id capture and `FinalAccumulator` (with `LiveCommitPolicy`)
ensures a late partial never clobbers the final text. Touching live-commit
ordering without these will produce duplicated or truncated dictation that
only reproduces under timing pressure.

### Crypto has two deliberately awkward seams

`HistoryCrypto` seals clipboard history with `EncryptedFile`. EncryptedFile
binds its auth tag to the **file name**, so the implementation seals and opens
through a fixed scratch filename — that is intentional, not a bug. Its
software-Tink fallback is gated on the AndroidKeyStore provider being absent,
which in practice means Robolectric only.
`ClipboardStore.forContext` always wires the encrypted implementation; never
wire `NoOpHistoryCrypto` in production code (tests pass it explicitly).

### Pure-logic seams are where tests live

`*Policy.kt` files (`ClipboardPolicy`, `FloatingMicPolicy`, `ImeLayoutPolicy`,
`LiveCommitPolicy`, `MicPermissionPolicy`, `PasswordFieldPolicy`) are
JVM-testable and carry the decision logic that would otherwise be buried in
the two 1400-line service classes. `NodalPlateView` is intentionally not
unit-tested — its maths (settle, dust, the level follower, the frame cadence)
lives in `NodalModePolicy`, which is. (`WaveformView` is the retired
predecessor of that view; its geometry helper still lives in `ImeLayoutPolicy`.) When a new behaviour needs
a test, the expected move is to extract it into a policy, not to mock a
Service.

`PasswordFieldPolicy` has exactly one implementation, delegated to by the IME,
the clipboard gate, and the overlay. Never re-derive the variation/input-type
checks in a caller.

### Concurrency and sharing

`ClipboardStore` serializes on a process-wide lock and exposes sync +
`*Async` variants. `LlmClient` rotates API keys round-robin: a 429 advances to
the next key inside the same request and moves the cursor for even spread; any
non-429 (e.g. 401) fails fast so a bad key can't burn quota on good ones. Both
are shared by the keyboard and floating paths, so they must stay thread-safe.

## Constraints that are hard requirements

These are privacy invariants, not preferences. Violating them is a regression
even if tests pass:

- Only `INTERNET` + `RECORD_AUDIO` are declared in the manifest. Do not add
  permissions (no `POST_NOTIFICATIONS`, no notification listener).
- Audio is memory-only and nulled after each request. Never write audio to
  disk.
- API keys live only in `EncryptedSharedPreferences`. Never log keys or
  transcripts; diagnostics are gated behind `BuildConfig.DEBUG`.
- `allowBackup="false"`, `FLAG_SECURE` on settings, and
  `cleartextTrafficPermitted=false` stay as they are.
- Dependencies must resolve from `google()` or `mavenCentral()` —
  `RepositoriesMode.FAIL_ON_PROJECT_REPOS` means no new repositories.
- `androidx.security:security-crypto` is pinned at `1.1.0-alpha06` on purpose.
  It was deprecated upstream in 1.1.0 with no drop-in replacement or migration
  guide. It is load-bearing (API keys + history sealing). Don't bump, trim, or
  modernize it piecemeal — that needs its own migration decision plus a crypto
  test pass. The comment in `app/build.gradle.kts` says the same thing; read it.

## Testing conventions

- All tests live in `src/test` (JVM). Never `src/androidTest`.
- Plain JUnit by default. Add `@RunWith(RobolectricTestRunner::class)` +
  `@Config(sdk = [34])` only when the test needs real `Context`,
  `SharedPreferences`, or resources.
- Prefer existing seams over mocks: `ClipboardStore.forDirectory(dir, crypto)`
  (Context-free, pass `NoOpHistoryCrypto`),
  `ApplicationProvider.getApplicationContext()`. MockK/Mockito only to isolate
  network or hardware; `MockWebServer` for `LlmClient`.
- `unitTests.isReturnDefaultValues` and `isIncludeAndroidResources` are already
  enabled in `app/build.gradle.kts`.
- Baseline: 242 `@Test` methods across 19 files; `LlmClientTest` is the
  largest (60) and covers key rotation and raw WebSocket finalization frames.
  Recount with `grep -rc '@Test' app/src/test/java/com/voiceime/*.kt` — this
  number rots, and it rots *silently*.

## Release flow

A `v*` tag runs `release.yml`, which **fails unless the tag equals
`versionName`** in `app/build.gradle.kts` (currently `1.8.1`, `versionCode`
20). Bump both there before tagging. Commit style is conventional commits
(`feat:` / `fix:` / `test:` / `docs:` / `refactor:` / `chore:`).

## Stale sources — don't trust these

- `docs/superpowers/plans/*.md` are historical task plans, not current
  instructions (and `.superpowers/` is gitignored).
- A count or a version written into prose is a fact with a shelf life. The
  README's "5-min auto-stop", its version string, and this file's own test
  baseline have each been wrong at the same time as the others — so when a
  document and the code disagree, the code wins, and when a document states a
  number, check it against the source before repeating it.
- The real recording cap is `AudioRecorder.MAX_DURATION_MS = 600_000L` (10 min),
  and the version is in `app/build.gradle.kts`.

Trust `app/build.gradle.kts` and the code over any prose document.