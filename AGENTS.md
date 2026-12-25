# AGENTS.md

Voice-only Android keyboard. Kotlin, single Gradle module `:app`, namespace
`com.voiceime`. `README.md` is the product overview; this file is what an agent
needs to change the code safely.

## Build & test

JDK **17** is required (Kotlin 2.2.21, AGP 8.11.1, Gradle 8.13 wrapper).

```bash
./gradlew :app:testDebugUnitTest --stacktrace                     # CI-parity test command
./gradlew :app:testDebugUnitTest --tests "com.voiceime.LlmClientTest" --stacktrace
./gradlew assembleDebug                                           # -> app/build/outputs/apk/debug/app-debug.apk
```

- If `testDebugUnitTest` passes on JDK 17, it passes on CI — CI runs the exact
  same task (`.github/workflows/android.yml`, `release.yml`). No lint/detekt/
  ktlint is configured; there is no `src/androidTest` and no emulator. Don't add
  CI steps that need a device.
- Test result XML: `app/build/test-results/testDebugUnitTest/TEST-*.xml`.
- `assembleRelease` reads `VOICEIME_KEYSTORE_FILE` / `VOICEIME_STORE_PASSWORD` /
  `VOICEIME_KEY_ALIAS` / `VOICEIME_KEY_PASSWORD`; without them it falls back to
  the debug keystore, so local release builds are not meaningful — use CI.

### Toolchain gotcha
`docs/testing-local-ci.md` documents a machine-specific toolchain
(`/teamspace/studios/this_studio/.android-toolchain/` + a Gradle proxy on
`127.0.0.1:18104`). That path may not exist on your box. On a host with only
JDK 25 and no Android SDK, Gradle 8.13 will not run at all — provision JDK 17 +
Android SDK `platforms;android-35` + `build-tools;35.0.0` first, and don't treat
an environment failure as a code failure.

## Testing conventions

- All tests live in `src/test` (JVM). Plain JUnit for pure logic; add
  `@RunWith(RobolectricTestRunner::class)` + `@Config(sdk = [34])` only when a
  test needs real `Context` / `SharedPreferences` / resources. Never
  `src/androidTest`.
- Prefer existing seams over mocks: `ClipboardStore.forDirectory(dir, crypto)`
  (Context-free, pass `NoOpHistoryCrypto`), `ApplicationProvider.getApplicationContext()`.
  Use MockK/Mockito only to isolate network or hardware; `MockWebServer` for
  `LlmClient`. `unitTests.isReturnDefaultValues` and `isIncludeAndroidResources`
  are already enabled.
- Baseline: 274 `@Test` methods across 20 files (`LlmClientTest` is the
  largest, 60). Recount with `grep -rc '@Test' app/src/test/java/com/voiceime/*.kt`;
  this number rots silently like every other count in prose. `NodalPlateView` is
  intentionally not unit-tested — its maths
  (settle, dust, the level follower, the frame cadence) lives in
  `NodalModePolicy`, which is. `AppSurfaceLayoutTest` is the one test that inflates
  layouts: Robolectric with real resources is the only way to prove the app
  surface's `R.id`s and styles resolve, and it pins the *order* of the settings
  page (verdict → evidence → rows) because that order is the design.

## Architecture (not obvious from filenames)

- **Two windows, two colour namespaces.** The IME runs under the platform's
  `Theme.DeviceDefault.InputMethod` and may not reference a `?attr/`; the
  activities run under `Theme.VoiceIme` and read `@color/app_*` only. Never let a
  `?attr/` into `ime_voice_view.xml` and never let an `ime_*` token into an
  activity layout — `make surface` enforces both directions. The palette is fixed
  (paper/ink in `values/`, ink/paper at night in `values-night/`), not
  wallpaper-derived, and `make contrast` proves every token clears its WCAG floor.
  ADR 0014 has the reasoning; `docs/design/app-surface.html` has the numbers.
- The app surface is a third surface and it is the only one an agent can safely
  restyle. It is two activities (`SettingsActivity`, `ClipboardHistoryActivity`)
  built from `@style/Widget.VoiceIme.Row*` and one shared sheet
  (`sheet_app.xml`, driven by `SettingsActivity.openSheet`). There is deliberately
  **no global Save**: a switch commits on tap, a sheet commits on Done, and
  `customPrompt` writes per keystroke because the store truncates. Do not reintroduce
  a save bar.
- Two input surfaces share the same `AudioRecorder` / `SettingsStore` /
  `LlmClient`: `VoiceImeService` (the `InputMethodService` keyboard) and the
  optional `FloatingMicAccessibilityService` (draggable AccessibilityService
  overlay). Only the floating service needs Accessibility; it must reject
  password fields and its own package before retaining a target. Password-field
  detection is `PasswordFieldPolicy` — one implementation, delegated to by the
  IME, the clipboard gate and the overlay — so never re-implement the variation
  checks in a caller.
- Transport selection is a model-name heuristic in `GeminiTransports.kt`:
  `isLiveModel` (names containing `-live` / `live-preview`) → `BidiGenerateContent`
  WebSocket via `LiveSocket`; the Interactions allowlist → `/interactions`;
  otherwise REST `POST {base}/models/{model}:generateContent` with inline base64
  WAV. There is runtime fallback on transport mismatch — keep new models
  consistent with this routing.
- `HistoryCrypto` seals history via `EncryptedFile`; because EncryptedFile binds
  its auth tag to the file name it seals/opens through a fixed scratch filename.
  Its software-Tink fallback is gated on the AndroidKeyStore provider being
  absent (i.e. Robolectric only). `ClipboardStore.forContext` always wires the
  encrypted impl — never wire `NoOpHistoryCrypto` in production.
- `ClipboardStore` serializes on a process-wide lock and exposes sync + `*Async`
  variants. `LlmClient` rotates API keys round-robin (429 → next key; non-429
  fails fast). Both are shared by the keyboard and floating paths.

## Constraints

- `RepositoriesMode.FAIL_ON_PROJECT_REPOS`: dependencies must resolve from
  `google()` or `mavenCentral()` — no new repositories.
- Privacy invariants are hard requirements, not preferences: only `INTERNET` +
  `RECORD_AUDIO` are declared; audio is memory-only and nulled after each
  request; keys live only in `EncryptedSharedPreferences`; `allowBackup=false`;
  cleartext is blocked (`cleartextTrafficPermitted=false`). Do **not** add
  permissions, persist audio to disk, store keys unencrypted, or log keys /
  transcripts — diagnostics are gated behind `BuildConfig.DEBUG`.
- The crypto dependency is frozen on purpose: `androidx.security:security-crypto`
  is pinned at `1.1.0-alpha06` even though `EncryptedSharedPreferences`,
  `EncryptedFile` and `MasterKey` were deprecated upstream in 1.1.0 (stable
  2025-07) with no replacement or migration guide. It still works and protects
  the API keys and clipboard history. Don't bump it or swap it out without a
  deliberate migration — see the comment in `app/build.gradle.kts`.
- Release flow: a `v*` tag runs `release.yml`, which fails unless the tag equals
  `versionName` in `app/build.gradle.kts` (currently `1.9.1`, `versionCode` 23).
  Bump both there. `versionCode` is a lifetime maximum, not a per-branch counter:
  compare it against **every branch** before raising it (LEARNINGS 45), because a
  release cut low refuses to install over an existing build.
- Commit style: conventional commits (`feat:` / `fix:` / `test:` / `docs:` …).

## Stale sources

A count or a version written into prose is a fact with a shelf life, and this
repo has had several wrong at once — the README's auto-stop figure and version
string, and this file's own test count. Trust `app/build.gradle.kts` and the
code: the recording cap is `AudioRecorder.MAX_DURATION_MS = 600_000` (10 min).
When a document states a number, check it against the source before repeating it.
`docs/superpowers/plans/*.md` are historical task plans (and `.superpowers/` is
gitignored), not current instructions.

## What can be tested where

Only two things are provable on a bare machine (JDK 25, no Android SDK): the **standalone
gates** (`make check`) and the **pure-JVM policies** — `NodalModePolicy` and `ImeLayoutPolicy`
have no Android imports, so their maths can be executed directly. Everything else waits for CI:

| Runs locally | Needs CI (JDK 17 + platform-35) |
| --- | --- |
| `make check` — docs + contrast + surface gates, stdlib Python | Kotlin compilation of all of `app/src/main` |
| `NodalModePolicyTest`, `ImeLayoutPolicyTest`, `WindowSizeClassPolicyTest` (pure JVM) | `aapt2` resource linking of every `res/values*/` edit |
| standing-alone harnesses for policy maths | anything needing `Context`, `Canvas`, or a device |

**Responsive.** Window size classes drive the app surface's geometry —
`WindowSizeClassPolicy` (pure, JVM-tested) holds the official width/height
breakpoints, the reading-column cap per width class (compact: no cap; medium
680dp, expanded 720dp, large 840dp, extra-large 960dp) and the sheet's
bottom-vs-floating width/margin rules. Columns and the sheet panel are
`com.voiceime.ui.AdaptiveColumnLayout` children, measured to
`min(available, cap)` and centred on every measure pass — never a fixed-width
column (it overflows a narrow window; ADR 0015, LEARNINGS 46) and never
`android:maxWidth` (ignored on view groups; LEARNINGS 42). The sheet body sits
in a `ScrollView` so compact height (phone landscape, short desktop windows)
scrolls. One qualifier family, `sw`, still owns type/spacing tiers (LEARNINGS
43); width-class decisions are made in code from the window's configuration.
Both activities re-request insets and re-apply chrome on
`onConfigurationChanged`. Values-only: `android:configChanges` includes
`screenSize`, so a `layout-*` folder would never load.
| `tools/check_contrast.py` — WCAG ratios of every `app_*` token | `AppSurfaceLayoutTest` — real layout inflation |

The three standalone gates are not the old single docs gate. `check_contrast.py` computes the
WCAG ratio of every app-surface token against both grounds it can sit on; `check_app_surface.py`
resolves every `R.*` / `@type` reference, keeps the `app_*` and `ime_*` namespaces apart, and
checks that every id bound to a `lateinit` property is reachable from its activity's content
layout (following `<include>`). They were added with the app-surface redesign (ADR 0014) because
the defects they catch — a tertiary token at 2.87:1, an `R.color` that resolves to nothing, a
`findViewById` that returns null because the view lives in a file the page never included — are
invisible in a diff and indistinguishable from correct code.

That third check exists because of LEARNINGS 41: every other gate passed, the release APK built,
and the app crashed on launch. **Each gate was confirmed to fail by reintroducing the defect it
was written for before it was trusted — and the id check needed a second attempt, because its
first version walked a directory that contained no Kotlin files and reported success.**

Before pushing anything under `app/`, run `make surface`: it resolves every `R.color.` /
`R.id.` / `R.string.` / `R.plurals.` / `R.dimen.` / `R.drawable.` against the XML that defines
it and fails on a duplicate `name=` in one values folder. A missing resource and a duplicate
name are both compile errors that an editor shows as perfectly ordinary code; that grep used to
be a manual instruction and is now a gate. See ADR 0005 and LEARNINGS 5-6.

## Decisions and learnings

Two numbered, append-only logs — ported from the SR2 project:

- **`docs/decisions/NNNN-kebab-title.md`** — one MADR file per choice: frontmatter
  (`status` / `date` / `deciders`) plus Context, Decision Drivers, Considered Options,
  Decision Outcome. A decision records a *choice*.
- **`docs/LEARNINGS.md`** — numbered corrections, each ending in a **Rule.** paragraph.
  A learning records a *correction*. Never renumbered, never rewritten.

Read them before reversing anything that looks deliberate: the "why" is usually not
recoverable from the code. For example, `NodalModePolicy` has two tolerance constants
because a single one silently halved every reported figure — ADR 0003 and LEARNINGS 1.

`make check` runs the docs gate (`tools/check_docs.py`, stdlib only, no JDK needed). It
fails on a numbering gap, a bad filename, missing frontmatter or a missing MADR section,
an unlisted file, an index entry naming a file that is gone, and a learnings entry that
lost its **Rule.** tail. The index in `docs/decisions/README.md` is a **derived**
artefact: adding a decision means adding one index line, and forgetting it fails the gate.
