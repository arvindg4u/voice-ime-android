---
status: accepted
date: 2026-12-10
deciders: owner, agent
---

# Only the docs gate and the policy run here; the app itself is proven on CI

## Context and Problem Statement

This machine has **JDK 25 and no Android SDK**, and Gradle 8.7 will not run on a JDK newer
than 17 — it fails during configuration, before compiling a single file. So the normal
verification loop (`./gradlew :app:testDebugUnitTest`, `assembleDebug`) is unavailable
here for every change to the app, including the NODAL plate and its swap into the IME
layout.

That is a fact about the machine, not about the code, and the two must not be confused. A
configuration failure that looks like a build failure invites someone to "fix" working code.
It also invites the opposite error: treating a green docs gate as if the app had been
tested.

## Decision Drivers

* **An environment failure must not read as a code failure.** `AGENTS.md` already warns
  about this; the risk grows as more code lands without a local build.
* **Some verification genuinely is possible here.** The plate's maths is pure JVM code
  with no Android imports, so it can be executed without Gradle; the docs gate is stdlib
  Python. Both should run, and run often.
* **The rest must be delegated, and said out loud.** Kotlin compilation, resource linking,
  and anything touching `Context` or a `Canvas` can only be proven on CI.
* **A gate that silently does nothing is worse than no gate.** `make check` must not
  appear to cover the app when it cannot.

## Considered Options

1. **Install JDK 17 and the Android SDK on this machine.** Not chosen for this pass:
   provisioning is a real setup task and the box may not keep it across sessions. Worth
   revisiting if local app builds are wanted regularly.
2. **Make `make check` run Gradle and let it fail.** Rejected — that turns a missing SDK
   into a red build and trains everyone to ignore it.
3. **Split the gates by what can actually run: docs and policy here, everything else on
   CI; `make check` runs only what this machine can prove, and says so.** Chosen.
4. **Skip local verification entirely and rely on CI.** Rejected: the policy's two real
   bugs were both found by executing it locally in a harness, and neither would have been
   caught by a compile.

## Decision Outcome

**Runs here, and is part of `make check`:**

* `python3 tools/check_docs.py` — the docs gate. Stdlib only, no JDK, no SDK.
* `NodalModePolicyTest` — pure JVM, no Android imports, runnable via Gradle when a JDK 17
  is present. Its maths was additionally executed through a standalone Java harness while
  Gradle was unavailable, which is how the tolerance bug in ADR 0003 was found.

**Does not run here, and must be proven on CI:**

* Kotlin compilation of everything under `app/src/main` — including `NodalPlateView` and
  the edited `VoiceImeService`.
* Android resource linking (`aapt2`) for the changed `ime_colors.xml`,
  `values-v31/ime_colors.xml`, and `ime_voice_view.xml`. Duplicate resource names and
  unresolvable `R.color.*` references fail here and nowhere else.
* Anything needing `Context`, a `Canvas`, a `SharedPreferences`, or a device:
  `NodalPlateView.onDraw`, the layout inflation under
  `Theme.DeviceDefault.InputMethod`, the phase swap in `renderState`, and the drift loop.

**`make check` reflects this split.** `make docs` is the whole of what `check` proves
locally; `make test` and `make build` assert `ANDROID_HOME` is set and fail with a pointer
to `AGENTS.md` rather than a cryptic Gradle configuration error.

**GitHub CI is the authority for the app.** `.github/workflows/android.yml` runs
`testDebugUnitTest` then `assembleDebug` on JDK 17 with `platforms;android-34`, and it is
what the release tag depends on.

## Consequences

* **A local `make check` passing means "the documents are consistent and the maths is
  right"** — not "the app compiles". That sentence is now in `CLAUDE.md` and `AGENTS.md`,
  because the gap is exactly the kind of thing a fresh session over-trusts.
* **Resource errors are invisible until CI.** Three were made in this change and caught by
  reading rather than compiling: a duplicate `<color>` name, six `R.color.nodal_*`
  references that did not match `ime_nodal_*`, and a `values-v31` override that would have
  given modern devices a wallpaper-coloured dot on an ink plate. Each is named in
  `LEARNINGS.md` so the next session knows to grep for it.
* **The feedback loop for anything visual is a CI round trip, or the concept page.** The
  browser page at `docs/design/nodal.html` renders the same algorithm and was the only way
  to see the figure; it is not the Android view, and the two can drift.
* **Installing the toolchain stays an open option.** If local app builds are wanted
  routinely, option 1 becomes the right call and this decision should be superseded rather
  than quietly ignored.

## Verified

* **What was executed on this machine:** the docs gate, against six deliberately
  introduced failures (a numbering gap, a bad filename, missing frontmatter, a missing
  MADR section, an unlisted file, an index entry naming a missing file) — each was caught
  and named, and the gate returned to green after restore. The `LEARNINGS.md` tail check
  was exercised the same way by deleting an entry's closing **Rule.** paragraph.
* **Also executed:** the plate algorithm through a standalone Java harness mirroring the
  Kotlin, which found the two-tolerance bug and the non-monotone settle (ADR 0003), and
  the timing measurement that decided the settle belongs off the UI thread.
* **What was NOT executed, and is unproven:** every line of `NodalPlateView.kt`, its
  inflation from `ime_voice_view.xml` under the system input-method theme, the resource
  linking of the changed colour files, and the phase swap in `VoiceImeService`. These have
  been read and structure-checked (balanced delimiters, every `R.color` reference resolving
  to a defined resource) but never compiled. **CI is the first compile this change gets.**

## References

* `AGENTS.md` — "Toolchain gotcha", the same warning stated for a human reader
* ADR 0003 — the two tolerances, found by harness execution rather than compilation
* `docs/LEARNINGS.md` — entries 5-7, the three resource-level defects that only CI would
  have caught, and how they were found instead
* `.github/workflows/android.yml` — the JDK 17 + platform-34 job that is the real gate
* `Makefile` — the split this decision describes