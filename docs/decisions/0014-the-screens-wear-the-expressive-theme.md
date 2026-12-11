---
status: accepted
date: 2026-12-11
deciders: owner, agent
---

# The screens wear the Expressive theme

## Context and Problem Statement

The keyboard had been through four ADRs of its own (0007–0013), and the *app* around it had not
been touched at all: a settings screen and a clipboard manager, both plain `PreferenceScreen`-era
layouts, both carrying the theme they were born with. The owner's request was explicit about
restraint and about currency at the same time: *"There is a very simple, basic, simplistic system,
no too much heavy anything else, just mostly config and settings... I want to give some new
front-end design... just simplistic, minimalistic, compact design and new UX design."* and then,
when the first reading of that seemed to point at a light touch, *"But I want latest design... I
want latest expressive or whatever latest is there."*

Those two instructions sit in tension, and the tension is the problem. "Latest Expressive" and "no
heavy machinery" are not naturally the same project: Material 3 Expressive in the Android ecosystem
is Compose-first, and the Compose path would mean rebuilding two screens as new code in a codebase
that is deliberately Views-only, JVM-testable, and one Gradle module. The question this ADR answers
is which of the two was actually reachable, and what the smaller of the two costs.

A second, narrower question arrives with the first: **is the theme even available to this app?**
Answering that required establishing what version of Material Views carries Expressive, what
toolchain that version needs, and whether this repository's pinned toolchain could reach it.

## Decision Drivers

* **"Latest" and "heavy" are orthogonal axes, and Expressive sits on the good side of both.** The
  relevant fact is that *Material Views 1.14.0* — the **final** stable release of the Views library
  (MDC-Android) — is also *the release that brings Material 3 Expressive to Views*: expressive
  themes, an expressive list component, the emphasized type scale, and expressive styles for eleven
  existing components. So "latest Expressive" is available on the framework this app already uses,
  without a Compose migration. The two instructions were only in tension before that fact was
  pinned.
* **The toolchain bump is forced by the library, not chosen for its own sake.** Material Views
  1.14.0 is built with AGP 8.11.1 / Gradle 8.13. AGP 8.11 requires Gradle 8.13 minimum, SDK Build
  Tools 35.0.0 minimum, JDK 17, and supports up to API 36. And **AGP 8.9+ requires Kotlin 2.0.0+**,
  so the Kotlin bump is not optional alongside the AGP bump: it is the same bump. The repository was
  on Gradle 8.7 / AGP 8.7 with an older Kotlin, which cannot consume the 1.14.0 AAR.
* **Expressive is additive, so the bump buys the *option* and not a repaint.** An M3 screen does not
  change until it is asked to: the old corner sizes keep their values and the old type styles keep
  their weights. That is what makes "adopt the theme" a two-step — swap the theme, then earn the new
  look deliberately — rather than a single risky rewrite. It also means the app could take the theme
  and change nothing visible, which this decision does not: the screens were rebuilt as well.
* **AGP 9.x exists and is deliberately not taken.** It removes the `org.jetbrains.kotlin.android`
  plugin in favour of built-in Kotlin, which restructures every build file in the module. It adds no
  UI capability over 1.14.0. Taking the newest number for its own sake would be paying a build-file
  migration for nothing this task needs.
* **Compose is a different project, not a bigger commit.** Migrating the settings surface to Compose
  would mean a new test story (`src/test` is JVM-only here, with no `src/androidTest` and no
  emulator), a new rendering path, and — for the floating overlay and the IME itself — surfaces that
  Compose does not cover at all. The request named the app's *screens*; the IME is not one of them.
* **The IME is not themed by this, and must not be.** The keyboard window runs under
  `Theme.DeviceDefault.InputMethod`, so any `?attr/` reference or Material style throws
  `UnsupportedOperationException` at inflation and the keyboard never appears. `Theme.VoiceIme` is
  the app's theme; the IME surface is a separate, deliberately unthemed one. Whatever this decision
  does to the app, it must not reach the keyboard.

## Considered Options

1. **Stay on the current toolchain and restyle the screens by hand.** Rejected: it answers
   "minimalistic" and silently drops "latest", and the owner restated the second half explicitly
   after the first reading. It also leaves the app on a Material Views version that will receive no
   further releases, so the gap only widens.
2. **Bump to AGP 9.x and take the newest of everything.** Rejected: the Kotlin-plugin restructuring
   is cost with no UI return, and 8.11.1 is the pair Material 1.14.0 itself was built and tested
   with — the newest *fully-supported* combination, not the newest number. Jumping to 9.x would also
   move off the pair that JetBrains' KGP matrix actually blesses.
3. **Migrate the two screens to Compose and take Expressive on its home turf.** Rejected: heaviest
   of the options, and it would land Expressive on the *screens* while leaving the keyboard — the
   actual product — on the Views path, so the app would then maintain two UI toolkits. It is the
   right shape only if the keyboard itself is ever to become Compose, which is its own decision.
4. **Adopt the Expressive list component framework (`ListItemLayout`, `ListItemCardView`,
   `ListItemRevealLayout`, swipe-to-reveal, segmented cards).** Rejected: this is precisely the "too
   much heavy machinery" the owner ruled out. The settings screen is a short form, not a scrollable
   collection of rich list items; the framework's value is in lists that can be long, swipeable and
   segmented, and none of those properties is true here.
5. **Swap the theme to `Theme.Material3Expressive.DynamicColors.DayNight.NoActionBar` and rebuild
   both screens on the framework this app already uses.** Chosen.

## Decision Outcome

* **`Theme.VoiceIme` now parents `Theme.Material3Expressive.DynamicColors.DayNight.NoActionBar`.**
  The theme swap is the whole of the Expressive adoption at the theme level; everything the new look
  requires below it is per-screen work.
* **The toolchain moves, and only as far as the library forces.** Gradle 8.7 → 8.13, AGP 8.7 →
  8.11.1, Kotlin → 2.2.21, `compileSdk` → 35, `material` → 1.14.0. `minSdk` stays 26; **`targetSdk`
  stays 34** — it is a separate axis from `compileSdk` and nothing in this change needs it moved.
* **The JVM target lives in `kotlin { compilerOptions { } }`, not `android { kotlinOptions { } }`.**
  Kotlin 2.2.0 raised the `kotlinOptions` deprecation to an **error**, so the old block is not merely
  stale, it is a build failure. `JvmTarget.JVM_17` is set there.
* **CI moves with it**: both workflows install `platforms;android-35` and `build-tools;35.0.0`, and
  `release.yml` signs through `build-tools/35.0.0/apksigner`, because 35.0.0 is AGP 8.11's minimum
  and the tool the release job had been pinned to is no longer the one that ships.
* **Theme attributes are resolved by name at runtime, not through a library `R` class.** With
  `android.nonTransitiveRClass=true`, a library's `R` class is off the module's compile classpath, so
  `com.google.android.material.R.attr.*` and `androidx.appcompat.R.attr.*` do not compile at all.
  Attributes are global by *name* in the merged resource table at runtime, so `SettingsActivity`
  resolves them with `resources.getIdentifier(name, "attr", packageName)` and falls back to a
  constant when the lookup misses. This is a consequence of the toolchain, not a preference.
* **The two screens are rebuilt, not merely rethemed.** Settings became a compact instrument panel —
  status first, then setup, connection and personalization as short labelled rows, with editing
  moved into a sheet that re-parents the existing field rather than duplicating it. The clipboard
  manager was brought onto the same language. Both use one gutter token (`settings_gutter`) so the
  two screens cannot drift apart at their edges.
* **A small "last heard" surface was added**, and it is deliberately the least a feature can be:
  a memory-only holder with no `SharedPreferences`, no file, and no counter, because a persisted
  transcript is a stored transcript by another name — which the privacy invariants forbid. It keeps
  a bounded tail of the most recent commit and drops everything on process death.

## Consequences

* **The app now has a "latest" position that will not move again.** Material Views 1.14.0 is the
  final stable Views release. There is no 1.15.0 to plan toward; the next material change to this
  app's UI is a Compose migration or nothing. That is a real ceiling, and it is the accepted cost of
  choosing Views here — recorded so that a future reader does not go looking for the next AAR.
* **`compileSdk` and `targetSdk` are now deliberately different (35 vs 34).** The gate that would
  normally flag this is not configured in this repository (no lint/detekt/ktlint), so the difference
  is a decision to be maintained by reading, not by a check. If a future change wants `targetSdk`
  35, that is its own decision with its own behaviour audit, not a correction of a mistake.
* **Settings' attribute lookups are string-based, so a typo fails at runtime, not at compile time.**
  The fallback constant means a miss degrades to a neutral tint rather than crashing, which is the
  right failure for a cosmetic lookup and the wrong failure for anything load-bearing — so no
  *functional* colour is resolved this way.
* **Two documents and the ADR log moved with the toolchain.** `CLAUDE.md`, `AGENTS.md` and
  `docs/testing-local-ci.md` state the Kotlin/AGP/Gradle/platform/build-tools versions, and each was
  carrying the old ones; the README's recording cap and version string were corrected in the same
  pass. A version written into prose is a fact with a shelf life (LEARNINGS 30, 37).
* **The IME is untouched and must stay untouched.** Nothing in this decision applies to
  `ime_voice_view.xml` or the `@color/ime_*` tokens; the keyboard's window is not the app's theme,
  and the two must not be made to share one.

## Verified

* **Material Views 1.14.0 is the final stable Views release and the one that brings M3 Expressive to
  Views** — material-components-android release 1.14.0 ("Added Expressive styles", "Refactor
  Material3Expressive Dynamic Color Themes", expressive SearchView/SearchBar work) and Material's own
  guidance: "To focus on Compose going forward, Material Views 1.14.0 (MDC-Android) will be our final
  stable release for the Views library."
* **AGP 8.11 compatibility** — *Android Gradle plugin 8.11.0 release notes*: "The maximum API level
  that Android Gradle Plugin 8.11 supports is API level 36", Gradle minimum/default 8.13, SDK Build
  Tools minimum/default 35.0.0, JDK 17.
* **Kotlin ↔ AGP ↔ Gradle pairing** — JetBrains' Kotlin Gradle plugin compatibility matrix:
  KGP 2.2.20–2.2.21 → Gradle 7.6.3–8.14, AGP 7.3.1–8.11.1.
* **`kotlinOptions` is an error in Kotlin 2.2** — Kotlin's own migration notes: "Kotlin 2.2.0 raised
  the `kotlinOptions` deprecation to an error."
* **`android.nonTransitiveRClass=true` keeps a library `R` off the compile classpath** — the AGP
  build-option reference for `nonTransitiveRClass`.
* **Expressive is additive** — Material's Expressive guidance: an M3 screen does not change until it
  is asked to; old corner sizes and type weights are preserved.
* **The IME window is not themed by the app theme** — *Create an input method*, and the
  `Theme.DeviceDefault.InputMethod` constraint recorded in ADR 0002 and LEARNINGS 20.

## References

* ADR 0002 — the plate is drawn, not themed; the same "this surface is not that surface" shape
* ADR 0005 — only the gate that can run here; why every one of these changes is proven on CI
* LEARNINGS 20 — an `?attr/` reference in the IME window throws at inflation
* LEARNINGS 30, 37 — a version written into prose is a fact with a shelf life
* `app/build.gradle.kts` — the toolchain, and the note on why the JVM target lives in `kotlin { }`
* `app/src/main/res/values/themes.xml` — `Theme.VoiceIme`, the app theme the IME does not use
* `docs/design/settings.html` — the concept the rebuilt settings screen was measured against
