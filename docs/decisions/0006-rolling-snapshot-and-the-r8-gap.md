---
status: accepted
date: 2026-12-10
deciders: owner, agent
---

# A rolling snapshot release, and a release-variant build that proves the keep rules

## Context and Problem Statement

CI built only the debug variant. That was enough while the app was small, but the NODAL
change exposed what it cannot see: **`assembleDebug` does not minify**, so it never runs R8
and never reads `app/proguard-rules.pro`.

The layout inflated `NodalPlateView` by name. R8's reachability analysis cannot see a class
that only a layout string references, so without a keep rule the class is renamed or
stripped and inflation throws `ClassNotFoundException` — **in the release build only**.
`proguard-rules.pro` still carried a keep rule for `WaveformView`, the view the plate
replaced, and none for its replacement.

Separately, getting a build onto a phone meant either a nine-character version tag whose
`versionName` had to match exactly, or digging an APK out of the Actions artifact pool,
which is a single account-wide quota shared with every other repository.

## Decision Drivers

* **A class of bug existed that no gate could fail.** A missing R8 keep rule is invisible to
  the debug build, invisible to unit tests, and invisible to reading the source. It is a
  runtime crash on the release variant and nothing else.
* **A rolling artifact should not need a release.** "Build me the current main to sideload"
  and "cut release 1.6.5" are different intentions and were both being served by a tag.
* **Artifacts are a shared, bounded resource.** They draw on one account-wide pool; release
  assets do not.
* **Signing must be honest.** A snapshot silently signed with the debug key looks green and
  then refuses to install over an installed release APK.

## Considered Options

1. **Keep `assembleDebug` only, and add the keep rule by hand.** Rejected: it fixes this
   instance and leaves the class of bug unguarded. The next custom view would repeat it.
2. **Build release on every push and publish it as a real release.** Rejected: a release
   per push is noise, and the tag/versionName check in `release.yml` exists to stop exactly
   that.
3. **Port study-tutor's shape — a `docs` job, a `build` job that `needs` it, and a rolling
   `snapshot` prerelease — and add the release-variant build.** Chosen.
4. **Copy study-tutor's workflow verbatim, action versions included.** Rejected: it runs
   `checkout@v7`, `setup-java@v6`, `setup-android@v4`, `upload-artifact@v7`,
   `softprops/action-gh-release@v3` and JDK 21. Those are green *there*, but this repo has
   only ever proven `@v4` / `v3` / `@v2` on JDK 17, and an unproven action version fails
   immediately. The shape was ported; the pins stayed this repo's.

## Decision Outcome

* **`android.yml` becomes a two-job workflow.** `docs` runs `tools/check_docs.py` with
  stdlib Python in seconds; `build` declares `needs: docs`, so an unindexed decision fails
  before a three-minute Gradle build rather than after it.
* **`workflow_dispatch` is added**, so a snapshot can be requested by hand.
* **`concurrency` cancels a superseded run on the same ref** — only the newest commit needs
  building.
* **A release-variant build is part of the gate**: `./gradlew assembleRelease --stacktrace`
  after the debug build. It is the only step that exercises R8, `proguard-rules.pro` and
  resource shrinking.
* **A rolling prerelease is published on `main` pushes** as tag `snapshot`, named "Latest
  build (snapshot)", holding the debug APK. The stable download path, and a single asset
  that is overwritten rather than accumulating.
* **The snapshot is debug-signed on purpose** and says so in its body; `release.yml` keeps
  owning real releases and the tag-equals-`versionName` check.
* **`proguard-rules.pro` keeps both custom views**, `WaveformView` and `NodalPlateView`,
  with the comment now stating why the class of bug cannot be caught by a debug build.

## Consequences

* **Every push now pays ~40s for a minified build**, and gains the only check that can fail
  on a missing keep rule.
* **The `snapshot` tag is a moving target** — its release is overwritten each time. That is
  the intent, but it means the asset URL is not a stable reference to a specific build; the
  commit sha is in the body for that.
* **`release.yml` is unchanged and still requires a `v*` tag**, so the two paths stay
  distinct: `snapshot` is a convenience, `v*` is a release.
* **Secrets are optional.** Without `VOICEIME_KEYSTORE_B64` the snapshot falls back to the
  debug keystore and the step logs which key it used, rather than failing or silently
  pretending to be signed.
* **`contents: write` is granted to the `build` job only**, not workflow-wide, and only so
  it can publish the snapshot.

## Verified

* **The defect this decision is really about was real and is now fixed.**
  `proguard-rules.pro` kept `WaveformView` and not `NodalPlateView`, while the layout named
  the latter. No gate in the repository could have failed on it.
* **The pattern was confirmed working, not assumed.** study-tutor runs this shape with four
  consecutive green runs on `main`, and its `snapshot` prerelease exists
  (`Latest build (snapshot)`, tag `snapshot`, published 2026-11-29), with the publish step
  visible in a green run's log.
* **The action versions ported are the ones this repo has already proven green** in five
  runs on `main`, rather than the newer ones study-tutor uses.
* **What is unverified:** the new workflow itself has not run yet. The release-variant build,
  the `docs` job, the `needs:` ordering and the snapshot publish are all first exercised by
  the next push.

## References

* `study-tutor/.github/workflows/android.yml` — the system this was ported from
* `call-announcer/.github/workflows/android.yml` — the same shape, without the docs job
* ADR 0005 — the split between what runs locally and what needs CI; this decision adds the
  release-variant build to the CI side and explains why `assembleDebug` alone was not enough
* `app/proguard-rules.pro` — the two keep rules, and the comment that says a debug build
  can never catch their absence
* `.github/workflows/release.yml` — unchanged; still the only path that publishes a versioned
  release