# Learnings

Numbered, append-only corrections. A **decision** records a choice and lives in
[`decisions/`](decisions/); a **learning** records a correction — something that was
believed, then found to be otherwise. Entries are never renumbered and never rewritten;
if a later entry supersedes one, it says so.

`tools/check_docs.py` proves the numbering is contiguous from 1 and that every entry still
ends with a **Rule.** paragraph, so an entry cannot be silently truncated or inserted out
of order.

---

## 1. A constant can be right for one question and wrong for another

`NodalModePolicy` needed a threshold meaning "this grain is close enough to a nodal line
to stop walking". It used `0.05f`, which was correct for that. The same constant was then
reused to answer "is this grain visibly on the line", and it was wrong there by roughly a
factor of two: the readout said idle was 37% resolved when the figure was 84%.

The reason it survived review is that **nothing about the drawing was wrong**. The plate
rendered a believable figure at either tolerance. Only the number disagreed, and the
number was the one value nobody thought to check against an independent computation.

**Rule.** When one helper answers two questions, name two constants — and assert the
relationship between them. A single value that suits both is a coincidence, not a design.

## 2. Verify the artefact the browser actually receives, not the one you wrote

The concept page asked Google Fonts for Fraunces with `opsz,wght`, then set
`font-variation-settings: 'SOFT' … , 'WONK' …` in six places. Google Fonts' `css2`
endpoint serves **only the axes in the request URL**; every other axis is pinned to its
default. Reading the served file's `fvar` table showed two axes present, not four.

So the axis was silently ignored for the entire life of that draft, and the transcript's
"committed" state — the page's central typographic idea — was doing nothing but a
weight change. The code was syntactically perfect and the URL returned HTTP 200.

**Rule.** A stylesheet URL is a request, not a guarantee. For any font axis the design
depends on, read the served binary's `fvar` table and confirm the axis is there.

## 3. A measure of a thing must not be compared against a different point on that thing

The monotonicity test for grain settling reported that 12 of 400 grains ended up further
from a nodal line than they started. Fixing the algorithm did not make it zero, so the
test itself was examined: it measured `|field|` at the raw random start, while `settle`
begins by clamping that start onto the plate. Near the edge the two coordinates differ, so
the "before" and "after" were measurements of different points.

Two of the three defects in this area were in the test, not the code. The third — a real
one — was the algorithm genuinely pushing grains off lines they had started on, caused by
the kink in `|field|` where it is zero.

**Rule.** When a test fails, check whether it is measuring the same thing at both ends
before changing the implementation. A guard function that transforms its input has to be
called on both sides of the comparison.

## 4. A port is a chance to drop what does not apply, and that must be recorded

The decision-log gate came from a project with Apps Script deployment metadata, a
spreadsheet id, and a README whose anchors were worth checking. None of those exist here,
so those checks were dropped rather than stubbed with empty files.

Dropping them silently would have been the mistake: a future session comparing the two
copies would have seen a shorter file and assumed something had been lost. The ported
checker's docstring names what was removed and why, and ADR 0001 repeats it.

**Rule.** When porting a system between projects, delete the parts that do not apply and
write down which ones and why. A shorter port that explains itself is maintainable; one
that does not looks broken.

## 5. A resource reference that does not exist still looks like code

`NodalPlateView` was written with `R.color.nodal_ink`, `R.color.nodal_sand` and four
siblings. The resources are named `ime_nodal_*`. Six unresolved references — the view could
not compile — and nothing in the file looks wrong: `R.color.nodal_ink` is the shape every
Android colour reference takes.

The same edit also produced a **duplicate `<color>` name**: the NODAL block was appended
above four existing `ime_dot_*` declarations, and the new "status dot agrees with the
plate" replacements were added beside them rather than replacing them. `aapt2` rejects
duplicates outright; a text editor shows nothing amiss.

**Rule.** On a machine with no Android SDK, `R.*` references and resource names are prose,
not code. Grep every `R.color.` / `R.id.` / `R.string.` against the XML that defines it
before believing the change compiles, and check for duplicate `name=` in a file you edited.

## 6. A resource override in a qualifier folder silently wins on newer devices

`values-v31/ime_colors.xml` overrode `ime_dot_idle`, `ime_dot_recording`,
`ime_dot_uploading` and `ime_wave_bar` with wallpaper-derived `@android:color/system_*`
values. That was correct for a Material You keyboard. Against an ink plate it means the
status dot takes the user's wallpaper colour on Android 12+ and the plate's own hue on
Android 8-11 — the two disagree on exactly the devices most users have, and nothing in
either file says so.

The tokens were removed from the `values-v31` copy rather than edited, because the plate's
material does not follow the wallpaper at all (ADR 0004).

**Rule.** When a design stops following a theme, remove it from the qualifier folder, not
only from `values/`. An override you forgot about is a bug that ships only on newer devices.

## 7. The draw was cheap and the setup was expensive, which inverted the design

Intuition said a 3,000-grain particle field would be the expensive part of a per-frame
`onDraw`. Measurement said otherwise: drawing one frame over cached dust is **0.36 ms**,
while *settling* the 3,000 grains is **8.4 ms** — roughly 25-80 ms on a mid-range phone.

So the cost sits entirely in phase entry, not in drawing. The view therefore settles on a
background thread once per phase and keeps the result, instead of recomputing per frame.
Had the guess been trusted, the plate would have either dropped frames on every draw or
been declared too expensive for a keyboard.

**Rule.** Time the two halves before choosing an architecture. "This will be too slow to
draw" and "this will be too slow to compute" lead to opposite designs, and a guess picks
the wrong one about half the time.

## 8. A green build proved less than it looked like it proved

`assembleDebug` passed on CI for the NODAL change, and I treated that as the app compiling.
It is not the same claim. The debug variant does not minify, so it never runs R8 and never
reads `app/proguard-rules.pro` — and the layout inflates `NodalPlateView` **by name**, which
R8's reachability analysis cannot see. Without a keep rule the class is renamed or stripped
and inflation throws `ClassNotFoundException` in the release build only.

`proguard-rules.pro` kept `WaveformView` — the view the plate replaced — and nothing kept
its replacement. So the change was green on every gate and would have crashed on any release
build.

Two things made this invisible. The debug build cannot fail on it, and reading the layout
next to the proguard file is the only way to spot it, because the connection is a string.
Unit tests cannot reach it either: they never inflate the release variant.

**Rule.** Ask which build variant a gate actually builds. "CI is green" and "the release
artefact works" are different claims whenever minification, shrinking, or a resource-qualified
path sits between them — and a class named from XML is exactly that case.

## 9. Porting a workflow means porting its shape, not its pins

study-tutor's `android.yml` was the right shape to port: a `docs` job, a `build` job that
`needs` it, a rolling `snapshot` prerelease, `workflow_dispatch`, and concurrency that
cancels a superseded run. Its *pins* were wrong for this repo.

It ran `checkout@v7`, `setup-java@v6`, `setup-android@v4`, `upload-artifact@v7`,
`action-gh-release@v3` and JDK 21. All green there, all unproven here, where only
`@v4` / `@v3` / `@v2` on JDK 17 had ever run. Copying the file wholesale would have failed
on the first action, and the failure would have looked like a porting bug rather than a
version-pin mistake.

**Rule.** Port the structure and keep your own proven version pins. A workflow that is green
in a neighbouring repo is evidence about the structure, not about the action versions —
those were proven against that repo's runner and its dependency graph, not yours.

## 10. The obvious argument for a change is worth measuring before believing it

The case for replacing the IME's five-target transport bar with one press-and-hold strip
wrote itself: five 48dp targets plus spacing cannot fit a phone keyboard. That is wrong.
Five targets need 272dp and a 360dp-wide keyboard has 336dp inside its padding, and the
current row's measured widths leave its central pill 118dp even at the narrowest width. The
existing design fits the floor, and the argument built on top of it was false.

The real justification is aim, not size: five things to hit is five chances to miss, and one
full-width target flush to the bottom edge is both larger and more forgiving again.

I had the paragraph drafted with the false claim in it. Measuring first replaced a
rhetorically stronger argument with a true one.

**Rule.** Before writing "the current design cannot do X, therefore we change it", do the
arithmetic on X. A design argument that rests on a measurable premise is only as good as the
measurement, and an unmeasured one reads perfectly well while being wrong.

## 11. A precise-looking statistic is not evidence, and precision is the tell

Researching push-to-talk versus toggle turned up a number worth using: swiping the spacebar
to start voice input "reduces average text-entry task completion time by **42%** for
sentences >15 words (n = 87 engineers, median age 34, measured via keystroke-level modeling +
screen recording timestamping)", with a task-by-task table of milliseconds and NASA-TLX
scores.

It was almost the lead citation in a decision record. It traces to **one page**, on a
general tech-tips content site, with no named study, no authors, no venue and no
corroboration. Google's own Gboard research — the only first-party source on how that
keyboard's input works — reports no such figure, and describes typing-model accuracy work
instead.

What made it convincing was exactly what should have made it suspect. "n = 87 engineers,
median age 34, measured via keystroke-level modeling + screen recording timestamping" is a
methods paragraph for a study that does not exist. A real claim in that area would cite a
paper; a fabricated one supplies the methodology inline, because there is nowhere else for
it to live.

**Rule.** A number with a sample size and a method is not thereby a finding. Check that the
source is a venue — a paper, a named study, the vendor's own research — and that the figure
appears where the study reports its results, not only in someone's summary of it. When a
statistic is doing load-bearing work, an uncorroborated single origin means it does not go in.

## 12. A documented default belongs to the product that documented it

Designing the commit model for this app, I read that a voice interface commits a phrase on a
**1.5-second silence**, complete with the parameter name, and built a decision on it. Every
word of that was sourced. It was also about **a different vendor's API**. This app calls
Google's `gemini-3.5-transcribe-live`, whose own parameter for the same idea has a different
name and — per Google's manual-VAD guidance — a documented floor of **at least 500 ms**, with
the ~200 ms example called out as the value that fragments audio.

The worse failure was structural, not numeric. I told the client to split one capture into
per-phrase turns so each phrase could commit separately. Google's guidance says to pair voice
editing with manual VAD specifically so that "natural pauses while thinking through an edit
instruction do not split the turn early". The change would have broken the feature it was
meant to improve.

And the app already had the right answer, in a comment three lines above the code I was
reasoning about: automatic VAD is disabled **on purpose**, because the mic tap marks turn
boundaries and with auto-VAD on "the server keeps waiting for silence and the turn never
finalizes". I read around it.

**Rule.** Research the API you are actually calling, from that vendor, before importing a
pattern from the category. "Voice UIs commit on silence" is a fact about some products and a
falsehood about others; the transport's own source and its vendor's docs outrank any pattern
generalisation — and when the code holds a comment explaining why a default was rejected, that
comment is a finding, not background.

## 13. Adding a surface is not the same as moving to it

The caption view went in beside the existing status write rather than in place of it. The
result: every interim hypothesis and every finalized transcript was painted **twice** — once
on the new Canvas in the intended italic/roman pairing, and once in the old status `TextView`
in the system font, directly above it. Two lines of identical text in two typefaces.

The change looked complete because the new code was all there. Nothing in the diff was wrong;
what was missing was a **removal**. A surface that is added while its predecessor keeps
receiving the same data is invisible in review — every added line is correct, and the defect
lives in the line that is still present.

It surfaced immediately on a device, from a one-line description by someone looking at it.

Two related things came out of the same read. The status line is the *state* — "Recording…",
"Tap the mic and speak", the error messages — and the commit path's comment "Never reads
`[statusText]`" was only true by accident, because a failure was tracked separately. It is
true now. And the caption was cleared at take start but not at take end, so a finished
transcript sat under an idle status until the next take began.

**Rule.** When a new surface takes over a data path, grep for the old destination and remove
the write in the same change. "I added the new one" and "I moved to the new one" are different
claims, and only the second one is a fix.

## 14. A tested rule that no caller calls is a comment

`NodalCaptionPolicy` was written to hold Google's two buffer rules — VERBATIM appends a
segment, SMART replaces the session — with a test per documented sentence. The service then
did this:

```kotlin
liveFinalParts.append(text)     // the one thing Google says not to do
```

`bufferOpFor`, `normalizeFinal` and `shouldApplyFinal` were called from **nowhere in
`app/src/main`**. Only `NodalCaptionPolicyTest` referenced them. The seam was real, the tests
were green, and the live path never went through either: it hard-coded the branch the policy
existed to decide. Worse, the policy's own KDoc asserted "The app defaults to VERBATIM" when
`SettingsStore.smartMode` defaults to **true** — the doc was written to match the code the
author assumed, and the assumption was never checked against the setting.

The symptom was two transcripts on screen. The cause was one line, and the line was invisible
in review because a green test suite was standing in front of it. A test proves what the
*policy* computes; it proves nothing about whether production computes it.

Two things were true at once and only one was tested. Switching the mode to SMART did not
merely change the server's output shape — it changed who owns the buffer, and appending
across a re-cleaned cumulative resend is precisely the "earlier turns will be duplicated"
failure. The `FinalAccumulator`'s overlap collapse could not save it either: that compares
characters exactly, and SMART re-punctuates and re-cases the earlier text as the session
grows, so the overlap breaks at the first comma the cleaner adds.

The second half of the same report was an echo: after a final landed, the stale hypothesis was
still drawn above it. `shouldShowCaption` used `endsWith`, comparing raw strings, so committed
`"…tomorrow."` against a hypothesis of `"…tomorrow"` was not a match — and the committed
text's own prefix was painted above itself in the caption's italic face. Case, spacing and
punctuation are not differences in what was said.

**Rule.** Before claiming a policy seam is load-bearing, grep that its functions are called
from `src/main`, not just from `src/test`. And when a policy documents a default, read the
default's actual value rather than the value the surrounding code implies — a comment that
contradicts the setting is the defect, not the explanation.

## 15. An API can accept your argument and do nothing with it

Two calls in the caption view were being made, compiled, and ignored.

**`StaticLayout.Builder.setEllipsize(TruncateAt.START)`** looked like exactly the behaviour asked
for — keep the newest words, drop the oldest. It was a silent no-op on anything longer than one
line. AOSP's `StaticLayout.java`:

```java
// We only support start ellipsis on a single line
if (where == TextUtils.TruncateAt.START) {
    if (mMaximumVisibleLineCount == 1) { ...ellipsize... }
    else { Log.w(TAG, "Start Ellipsis only supported with one line"); }
}
```

`TextView` documents the same limit from the other side — "If `setMaxLines` has been used to set
two or more lines, only `END` and `MARQUEE` are supported (other ellipsizing types will not do
anything)". So the block did not hide its start; it wrapped past its budget and spilled into the
plate below. The call site read as correct because `TruncateAt.START` is a real mode, honoured
elsewhere in the same file by the status `TextView` — which is *single-line*, the one case where
it works.

**`values-land/integers.xml`** was written, was well-formed, passed the resource gate, and was
never read. `onCreateInputView` caches the view rather than re-inflating it:

```kotlin
rootView?.let { (it.parent as? ViewGroup)?.removeView(it); return it }
```

That cache is deliberate — it stops the system being handed a detached view — but it also means
the view survives the rotation holding the integer values it read from the *portrait* resources.
The platform did not re-inflate, so no qualifier was ever consulted. Google's `InputMethodInfo`
note covers this: "all of these configuration changes can impact the resource values seen by the
application, so you will generally need to re-retrieve all resources".

Both defects survived review and a green CI run for the same reason: nothing failed. A wrong
*value* throws; a no-op does not. And CI cannot rotate a device, so the only signal was someone
looking at the screen and describing it.

**Rule.** For a framework call that configures behaviour, confirm the mode is *supported in the
configuration you are using it in* — not merely that the method exists and the constant is real.
AOSP source is the tiebreaker when a doc is ambiguous, and its `Log.w` branches are where the
silent failures are documented. For a resource in a qualifier folder, prove the reader is
re-created or that it re-reads: writing the folder is not applying it.

## 16. A simulation catches the bug the real code would have shipped

The tail-trim that replaced the no-op ellipsis had an off-by-one in its drop formula:
`(over + 1) * length / lineCount` instead of `over * length / lineCount`. On a three-line block
with one line over, it dropped an extra line's worth — harmless. On a **one-line** block (the
landscape budget) `over` is always 1, so the formula dropped *everything but the last word*, and
the landscape ticker rendered a single character.

Nothing about the Kotlin looked wrong. `(over + 1)` has a plausible story: "plus the line we are
about to gain". It took ten lines of Python — the same greedy wrap, the same trim loop, run over
a three-sentence transcript at five budget/width pairs — to make the output visible. The one-line
case broke on the first run.

The toolchain cannot run this code locally at all (no Android SDK, JDK 25), so the choice was
between reasoning about the arithmetic and executing it. Reasoning had already failed once in
this exact file.

**Rule.** When new logic is arithmetic that no local test can reach, port it to a harness and run
it before shipping — not to prove it, but to *see* it. A formula that reads fine and produces
`"… w"` is a normal outcome of arithmetic written without looking at its output.

## 17. An amplitude parameter that is deliberately unused is a decision, not a gap

`NodalPlateView.setAmplitude` carried the recorder's level and threw it away — with a
`@Suppress("UNUSED_PARAMETER")` and a paragraph explaining that a plate "is driven by the mode,
and the mode is a property of the phase, not of the instantaneous amplitude". The reasoning was
sound about *the figure* and wrong about *the plate*. A plate being driven by a voice is not only
a shape; it is a shape plus how hard the sand is being thrown off the antinodes. Suppressing the
value kept the figure honest and made the view look broken: it reacted to whether the user spoke
and never to how loud, which is exactly what the report said — "not following my voice like the
waveform did".

The fix keeps the original insight and adds the missing half. Loudness still does not redraw the
figure; it scales the grain motion, the lattice brightness, the centre mark's swell and the frame
cadence. Both halves are now in `NodalModePolicy` and tested.

**The unused parameter is what made this invisible.** A `@Suppress` with a justification reads as
a considered choice, so no reviewer looks again — and it *was* considered, just not re-considered
when the view's job changed underneath it. A suppression is a claim about the present; nothing
re-checks it when the surrounding contract moves.

**Rule.** Treat a documented unused parameter as a question to re-ask whenever the component's
responsibility changes, and prefer the version of the design where the value is used for
*something* — even something small — over the version that explains why it cannot be. Wire
smoothing (fast attack, gradual release) is the standard shape for any live level, and the reason
is the same one the visualizer literature gives: raw per-chunk amplitude flickers.

## 18. The state row was saying what the pill already said

The keyboard had two places that reported the same state: a status line ("Tap the mic and speak",
"Recording… tap Stop when done") and the transport pill ("Tap to speak" / "Tap to stop", with the
play/pause icon, the timer and the accent fill). Both were correct, both were visible, and the
duplication cost a whole row of vertical space in a surface where vertical space is the scarce
resource — an IME sits under an app that still has to be readable.

This is LEARNINGS 13's shape again, one level up. There, a new view was added without removing the
old write to the same data. Here, two views had always reported the same thing and one of them was
redundant by construction. The giveaway is not a diff — nothing changed — but a *sentence that can
be produced in two places*, which is a question you can only ask by reading the rendered surface,
not the code.

Consolidating exposed a real bug in the process: the mic-blocked hint was written to the status
line and never cleared, so once the microphone recovered the warning stayed for the rest of the
take. It only became visible when the row's visibility was made explicit, because a permanently
visible row makes a stale message look intentional.

**Rule.** When one surface can express a state completely, delete the other rather than keeping
both in sync. And when a view's visibility changes from always-on to conditional, audit every
writer: an always-visible surface forgives a write that never gets cleared, and a conditional one
does not.

## 19. A test that failed was the defect, not the code

CI came back red on the amplitude work with one failure out of 230:

```
NodalModePolicyTest > the level falls back gradually, not instantly FAILED
    java.lang.AssertionError at NodalModePolicyTest.kt:281
```

The assertion was `afterSilence > 0.5f`. The follower's attack is 0.55, so one step
from 0 to 0.9 lands at 0.495 — below the threshold before the release even runs. The
release then keeps 82% of what was there, which is exactly the behaviour the test was
written to protect. The code was right and the number was invented.

`0.5` is a threshold that *looks* like a specification. It is close to the value the
code produces, it is round, and it reads as "most of the level survives" — so nothing
about it invites checking. It had no source: not a measurement, not a documented rate,
not a previous failure. It was chosen to be true of an implementation that does not
exist.

Rewritten as a share of the level that actually arrived (`afterSilence > attack * 0.5f`),
it tests the property rather than a coincidence, and it would still hold if either rate
were retuned — which is what a test of a smoothing curve should survive.

The same idea as LEARNINGS 11 (a precise-looking statistic is not evidence) applied to
a test rather than to a claim, and the same fix as LEARNINGS 7 (measure a thing against
itself, not against a number you assumed).

**Rule.** When a test fails and the code looks right, suspect the threshold before the
implementation, and ask what *source* the expected number has. A constant an author
picked to be satisficed by an imagined implementation is not a spec; assert a
relationship between measured values instead.

## 20. Fixing a deprecation warning found a wrong value

Three warnings had been carried for a while and were being treated as cosmetic. One was not.

`textSize = resources.getDimension(R.dimen.clip_popup_text_size) /
resources.displayMetrics.scaledDensity` reads as a unit conversion, and it was — a round trip.
`getDimension` already resolves the dimen's SP *unit* to pixels, so dividing by `scaledDensity`
converted px back to a number, which `TextView.textSize`'s setter then treated as SP and scaled
again. The net effect happened to land near the intended size, which is why nobody looked.

The arithmetic is not the problem. `scaledDensity` "was deprecated in API level 34 … this scalar
factor is **no longer accurate** due to adaptive non-linear font scaling". On a device using the
large end of the font-size setting, the conversion the formula is built on is simply wrong, so
the clipboard popup's rows rendered at a size the user never asked for. The deprecation warning
was the only signal, and it read as housekeeping.

The fix removes the conversion instead of modernising it: `setTextSize(COMPLEX_UNIT_PX,
getDimension(...))` states the unit the value is already in, so there is no round trip and no
scaling factor to be inaccurate. The two genuinely unused parameters (`livePath`'s `baseUrl`,
`failOnce`'s `cause`) were deleted rather than suppressed, because both read as configurability
the functions do not have.

**Rule.** A deprecation warning is a claim that a value or behaviour changed, not only that an
API will be removed — read *why* it was deprecated before deciding the fix is cosmetic. And when
a conversion has two steps, ask what unit the value is in at the midpoint: an expression that
cancels out to roughly the right answer hides whichever half is wrong.

## 21. Fixing a warning can move it instead of removing it

The `baseUrl` warning was "Parameter 'baseUrl' is never used" on
`livePath(baseUrl, key)`. Removing it from that function moved the same warning one
ring up the chain: `buildLiveAttemptSocket(host, baseUrl, key, …)` no longer used its
`baseUrl`, and past that `liveAttempt(host, baseUrl, key, …)` no longer used its own.
Three functions carried the parameter; only the leaf ever failed to read it.

CI caught this, not the local checks. A grep for `scaledDensity` or a brace balance says
nothing about whether a parameter became unused one call away, and the only other signal
would have been reading the whole call chain — which is exactly what the warning's own
text is a shortcut for.

The lesson is about the shape of a pass-through parameter. `liveTranscribe` genuinely uses
its `baseUrl` (it calls `liveHost(baseUrl)`), so the value is real at the top of the chain;
everything below it was handed the original argument and never consulted it. Removing it
from the leaf is the honest fix, and it obliges the rest of the chain to follow.

**Rule.** When you delete a parameter, follow the value up the call chain until it reaches
a frame that actually reads it, and delete it from every frame in between. A warning that
moves rather than disappears is an unfinished fix — CI is the place it shows up, so re-read
the build output after a warning fix instead of assuming the count went to zero.

## 22. The warning named four actions; five had the problem

The CI deprecation warning listed exactly what ran:

```
Node.js 20 is deprecated. The following actions target Node.js 20 ... :
actions/checkout@v4, actions/setup-java@v4, actions/upload-artifact@v4,
android-actions/setup-android@v3
```

Four actions, all real. But `softprops/action-gh-release@v2` declares `using: node20` too —
confirmed by reading its `action.yml`, the same way as the others — and it does not appear
on that list, because its step carries `if: github.ref == 'refs/heads/main'` and the branch
being built is not `main`. The warning is a report about the *executed path*, not about the
workflow.

Left alone, it would have surfaced later as a fresh warning on the first push to `main`,
looking like a new problem introduced by whatever that push contained.

The general shape: **a linter, a compiler, or a CI annotation reports on what it reached.**
That is usually the same set as "what you have", which is why the gap is so easy to miss —
and never quite the same set for anything conditional, dead-code-eliminated, or behind a flag.

**Rule.** Read a warning list as an upper bound on the problem, not a census of it. Before
calling a warning clean-up finished, grep the same construct across the whole file — every
`uses:` in the workflow, not the ones the last run happened to exercise.

## 23. I dropped a request because one half of it changed

Two things were asked for in one message: make the plate "not too much wider" (compact), and
make it respond to the voice. A report came back clarifying that the stretching was fine — so
the square-plate plan was abandoned, and the compactness went with it. The plate stayed
full-width for several commits, and the next report was "I told you to make it compact, but I
can see that there are no changes".

The two requests were independent. "The stretch is acceptable" answers the *shape* question; it
says nothing about *size*. Treating one clarification as cancelling the whole change was the
error, and it was invisible because the work that remained (the level response) was the part
being discussed at the time — a dropped requirement leaves no trace in a diff.

**Rule.** When a change carries more than one requirement and one of them is revised away,
re-read the original request and account for every part of it explicitly before moving on.
A clarification narrows a requirement; it does not retract the ones it did not mention.

## 24. The motion was wrong at rest, which is a shape problem, not a level problem

The plate's motion was scaled linearly from the input level, with a floor of a quarter. Both
halves were wrong in the same direction: at silence it still asked for 25% of full motion, and a
tenth of full volume asked for a tenth of the motion, which on a dense grain field still reads as
"something is happening". The report — "when I'm not speaking, less particle moving" — describes
the low end of the curve, not its range.

Squaring the level fixes the low end without changing the top: half volume now asks for 0.31 of
the motion instead of 0.5, a tenth asks for 0.09 instead of 0.1, and full volume is unchanged at
1.0. Density is thinned by the same curve, so a resting plate draws 240 of its 3000 grains
instead of all of them — which addresses the other half of "too much": the field looked busy
because it was full, not only because it moved.

Both are one-line changes to the mapping, and the mapping is what was wrong. Reaching for a lower
animation rate or fewer frames would have hidden the symptom while leaving a resting plate
proportionally as busy as a speaking one.

**Rule.** When a live visual is "too reactive", check the shape of the level→motion curve before
tuning its magnitude. A linear mapping is the default and it is almost never what a voice looks
like; and if a resting state is supposed to look still, the floor is part of the curve, not a
separate constant to nudge.

## 25. A measured assertion in a comment is still an assertion

The new pill's token file opened with a contrast note:

```
ime_on_accent  #FFFFFFFF  8.6:1   the label and icon
ime_key_rim    #59FFFFFF  1.9:1   a hairline; decorative, not text
```

Neither line was true. Computing them gave 9.6:1 and 5.1:1 for the label (against
the gradient's two ends, which the note did not distinguish) and 7.0:1 for the rim —
against the *seat*, not against white. The rim's colour was also named
`ime_key_rim` in prose while the token is `ime_transport_rim`.

Nothing failed, because a comment is not checked by anything. It is the same failure
as LEARNINGS 11 (a precise-looking statistic is not evidence) with a smaller blast
radius: a number written next to a value looks like a measurement, and the more
specific it looks the less it is questioned. These were specific to a tenth of a
point and invented.

There is a second-order cost. A wrong ratio in a comment is worse than no ratio,
because it will be trusted by the next person deciding whether a colour is legible —
and the one thing an accessibility figure must not be is plausible.

**Rule.** In a comment, either compute the figure or do not state one. Prefer a
command anyone can re-run over a number anyone has to trust; where a number is
unavoidable, name what it was measured *against*, since a ratio is between two
things and half of them are usually omitted.

## 26. Two wrong approaches to the same trim, and the right one was in the API

Keeping the newest words visible took three attempts.

The first guessed the cut point from `width / measureText("n")` and trimmed in a few
proportional steps. `"n"` is not an average glyph, the estimate was poor for prose, the loop
ran out of passes, and `TruncateAt.END` — carried as a "last resort" — caught the overflow. The
result was an ellipsis at **both** ends with the newest words inside the second one.

The second bisected for the largest tail that fits. Correct, but a dozen full layouts per
update, and this runs on every interim hypothesis.

The third asked the layout. `StaticLayout.getLineStart(lineCount - maxLines)` is exactly the
character where the wanted lines begin. Two or three layouts, exact, no search.

The API was there the whole time. It was not found by reasoning harder — it was found by asking
what the object I already had could already tell me, after two rounds of computing something it
had already computed.

**Rule.** Before writing a search or an estimate, check whether the object in hand already
exposes the boundary. A layout knows where its lines start; a measurement you derive is a
second, less accurate answer to a question the framework has already answered.

## 27. A qualifier is resolved before the views that need it exist

The light palette was written correctly and changed nothing. `values-night/` was selected by the
resource system, all four contrast ratios had been computed, and every token had a counterpart in
`values/` — and the keyboard stayed dark.

The reason is where the context comes from. The input view is inflated with the **service's**
context, and for an IME that context is created under the system's input-method window, whose
configuration was captured before the night mode was known. A `-night` qualifier is a property of
the configuration, not of a view, so a context holding the wrong one resolves the wrong palette
however correct the resources are.

The fix is one override — `attachBaseContext` rebuilding the base on the current configuration —
which is also the smallest possible fix: no theme, no conditional colour reads, no per-view
palette. Every `@color/ime_*` lookup then resolves through the right folder.

This is LEARNINGS 15's shape again (a value written but not read), with the twist that nothing
in the source looks wrong: the resources are right, and the failure is in *which context* asks
for them.

**Rule.** When a qualified resource does not take effect, check the context's configuration
before touching the resource. `values-night/` answers to `uiMode`, not to the setting, and the
context that inflates the UI is the one that decides.

## 28. A qualifier folder is named for what it matches, not for what it holds

The light/dark work was checked thoroughly and shipped inverted. `values-night/` was written with
the light palette in it and the dark palette left in `values/`. Every part of that passed its
check: the resources parsed, the qualifier spelling was confirmed against Google's ordering table,
the context handling was traced, all four contrast ratios were computed, and CI went green.

`night` matches the **night configuration**. So a device in dark mode resolved the paper palette
and a device in light mode resolved the ink one. Switching the system theme changed the colours —
to the wrong ones — which reads on screen as "no theme switching at all", because the state the
user is looking at never matches the one they asked for.

What makes this hard to see is that a directory name is the one part of a resource system nothing
validates. `aapt2` will happily compile `values-night/` full of pale values; a grep for missing
keys finds only missing *keys*, not misassigned *values*; and a test that asserts
`night → light` is asserting the bug. The whole check suite was pointed at *completeness* while the
defect was *direction*.

**Rule.** Before trusting a qualifier folder, state in one sentence which configuration it matches
and then read its top-level value: `-night` holds what a *night* device should see. If the file
opens with the palette you would want in daylight, the folders are swapped.

## 29. A duplicate check scoped to one file misses the duplicate that fails the build

The light/dark fix moved the legacy tokens (`ime_surface`, `ime_accent`, …) into
`ime_transport.xml`, and left the same declarations in `ime_colors.xml`. Both files are in
`values/`, so aapt2 refused the build:

```
ERROR: [color/ime_accent] values/ime_colors.xml  values/ime_transport.xml:
       Resource and asset merger: Duplicate resources
```

The check that should have caught it ran on every commit and reported clean, because it compared
resource names **within each file** and never **across the folder**. A `values/` folder is a
flat namespace: file names are arbitrary, and two files declaring one name collide. Nothing about
"no duplicates in this file" implies "no duplicates in this folder", and the passing check made
the gap invisible.

Google states the rule plainly: "If identical resources appear in the same source set, Gradle
cannot merge them and emits a resource merge error."

**Rule.** Scope a duplicate check to the namespace that actually collides. For Android `values/`
that is the **folder and its qualifier**, not the file — and for the same reason, check that
namespace in both the default and every qualifier directory, since each is its own namespace.

## 30. A search range's upper bound must satisfy the predicate it bounds

`layoutTail` bisects for the smallest cut that fits the block's line budget. Its upper bound was
`whole.getLineStart(whole.lineCount - maxLines)` — the line start that guarantees dropping a whole
line, which *is* guaranteed to fit the **bare** suffix. But what gets laid out is
`ELLIPSIS + suffix`, and `"… "` takes columns of its own. On a one-line budget those two columns
are enough to push the suffix onto a second line, so the one value the algorithm trusted was the
one value in the range where nothing fitted. The bisect then returned its fallback — a layout two
lines tall in a one-line box — and the block spilled into the plate below it.

The guard that would have caught it passed. Every step of the simulation asserted
`lines <= maxLines` on the value the function *returned at the hint*, which was fine; the overflow
appeared only on the path that moved the cut, and that path was not asserted until the flag was
instrumented and printed per step. A range whose upper bound does not itself satisfy the predicate
is not a range the search can be correct over, no matter how sound the loop is.

**Rule.** Before bisecting, check the bound, not just the loop: build the layout at `hi` and
confirm it satisfies the predicate. If `hi` is chosen for a *different* string than the one being
measured — a prefix, an ellipsis, a decorator — it is not a bound. Over the full range the
predicate (shorter suffix ⇒ never more lines) is monotone, so a plain lower-bound bisect is both
correct and cheap.

## 31. Attributes belong to the class that reads them, so a wrong one fails silently

`ime_voice_view.xml` capped its content column with `android:maxWidth` on a `LinearLayout`, and had
done since the strip was first written. It never capped anything. `android:maxWidth` is a
`TextView` attribute (`TextView#setMaxWidth`); `ViewGroup.LayoutParams` reads exactly
`layout_width` and `layout_height`, and an attribute a view's LayoutParams does not declare is
dropped at inflation with no warning, no log, and no lint error. On a phone the column was narrower
than the cap anyway, so the defect was invisible; on a tablet every strip ran edge to edge.

The same shape appeared twice more in this change. The line budgets went into an `<integer>` for
years while the only reader was a test — `ImeLayoutPolicy.contentWidthPx` was tested and never
called from `src/main` at all (this is LEARNINGS 14's shape). And `android:maxWidth`'s intended
replacement is applied from Kotlin precisely *because* the check that the XML "looks right" cannot
see an attribute that was never read.

**Rule.** When a layout attribute has no effect, verify the view class declares it before checking
the value. `?attr/`, `maxWidth`, `ems`, `letterSpacing` and their relatives are read by specific
classes; on any other class they are inert text. An inert attribute is indistinguishable from a
correct one by grep, by the parser, and by CI.

## 32. An unspecified qualifier is not a neutral one

Tablet responsiveness needed one combination neither existing folder covered:
`values-sw600dp/` carried the tablet strip heights and `values-land/` the landscape ones, and each
specifies one axis while leaving the other unspecified. On a tablet in landscape the platform
preferred the folder that specified the **higher-precedence** qualifier — smallest width ranks
above orientation in Table 2, which is titled "in order of precedence" — so the tablet portrait
values won and the device got a 52dp transport bar and a 40dp plate inside the shortest IME on the
platform.

The natural reading of two override folders is "these compose", which is why this is easy to miss.
They do not compose: a folder with an unspecified qualifier is merely *not excluded* on that axis,
and the tie is broken by precedence, not by combining. Nothing is added; one folder is chosen.

**Rule.** Treat an unspecified qualifier as "don't care", never as "default". When two override
folders each specify a different axis, add the folder that specifies both (`values-sw600dp-land/`)
rather than assuming they layer — and apply Google's "precedence is more important than the number
of qualifiers that exactly match" to predict which one a given device gets.

## 33. One token serving two roles fails at the role no one was looking at

`ime_nodal_sand` was the transcript's **body text** — deliberately near-black, and the file's own
comment recorded its ratio on paper, 14.8:1, because a comment must show the work. `NodalPlateView`
also painted its particles with it. On a dark ground that coincidence is invisible: the two roles
want nearly the same colour anyway, so a shared token costs nothing and looks deliberate. In light
mode the same sharing hands a decorative scatter the one colour a decorative scatter must not be —
the darkest thing on the screen — and the plate reads as though its particles had been switched off
or drawn in ink. The reported symptom was "particles are now black in light mode", which sounds
like a wrong colour and is actually a wrong *model*: one token, two roles, and the roles only
diverge in the theme nobody had rendered yet.

The fix is a second token (`ime_nodal_grain`), not a different value in the first. Giving
`ime_nodal_sand` a mid-tone would have fixed the plate by breaking the text — the two roles need
opposite contrast (14.8:1 for words read for meaning, 4.5:1 for a decorative field the eye should
not catch on), and no single value satisfies both.

**Rule.** When two elements share a colour token, name the role out loud for each. If the roles
answer to different constraints — legibility versus decoration, content versus ornament — they are
two tokens, even where they happen to hold the same value in one theme. Test it per theme: a shared
token that is transitional rather than a decision will look correct in whichever theme was built
first, which is exactly the theme least likely to be re-examined.

## 34. Guidance borrowed from the wrong surface is followed exactly and still wrong

ADR 0012 capped the keyboard's strip at 560dp and centred it, citing Google's adaptive guidance that
"text fields and boxes don't stretch to full width on large screens". Every mechanical part of that
was right: the cap computed the value the policy said, the layout centred it, the tests passed, and
the resulting device report was *"why not covering complete area in landscape in both device, want
full stretch"* — visible side gaps on both form factors.

The rule was quoted accurately and applied to something it is not about. Its own examples give it
away: bottom sheets, buttons, text fields and boxes — every one is a *control inside a wide app
window*, and the concern is a form element that has grown absurdly wide beside a single line of
label. An IME is not a control inside a window; it **is** the bottom of the display, so its window
width is its own width and an unpainted strip of it is a rendering fault rather than a margin.
Every system keyboard fills that window in landscape on a tablet.

What made this hard to catch is that no check could fail. The guidance was real, the quote was
verbatim, the code did what the comment claimed, and a reviewer who shared the premise would have
approved it — which is exactly the shape of the earlier defects in this log, a check pointed at the
wrong thing. The only detector was the device, because the defect is in the *premise*, and a premise
is not in the diff.

**Rule.** When applying outside guidance, name the surface it was written about before applying it —
and check the guidance's own examples, which usually name it. "Text fields don't stretch" is about a
control in a window; the keyboard is the window. If the examples are all a different kind of thing
than the one being changed, the rule is being borrowed.

## 35. Removing a feature means removing its test too, and a passing test is not a reason to keep it

Taking the cap out meant deleting `ImeLayoutPolicy.contentWidthPx` — and with it the test
`content width capped at max`, which had asserted `contentWidthPx(1280, 560) == 560` and three
sibling cases. The instinct is to keep it: it passes, it costs nothing, and deleting tests is the
direction a careless change moves.

It was not a reason to keep it. The test asserted the **arithmetic of a cap whose existence was the
defect**. Had it been left in place it would have gone red on the next CI run anyway, because the
function it calls would no longer exist — but the deeper point is that its four assertions could
never have failed on the bug that mattered, which was that the cap was there at all. A test can be
green, correct, well-named, and still be measuring the wrong quantity; that is LEARNINGS 14 with the
sign flipped (there, a policy no caller called; here, a policy whose only caller was the test).

**Rule.** When a feature is removed, remove the tests that assert it, and do not let "the test still
passes" stand in for "the behaviour is still wanted". Ask what would have to be true for the test to
fail, and whether that thing is the defect being fixed.

## 36. A document that agrees with an old commit is not a document that is wrong by accident

The README said "5-min auto-stop" and the code said `MAX_DURATION_MS = 600_000L`. The obvious
reading is "someone wrote the wrong number". The git history says otherwise, and the difference
matters for how it gets fixed.

`300_000L` was committed on 2026-09-11, in a commit whose message says "5-min long audio". The
README's line was written to match it. Then on 2026-09-29 the constant became `600_000L` in
`1d40e6b` — *"extend recording lifecycle"* — and the README line was rewritten **in that same
commit, still saying 5-min**. So the document was correct for eighteen days and has been wrong for
two and a half months, and the commit that broke it is the one that can be blamed for it precisely.

That trace is worth the two minutes it costs, because it changes both the fix and the wording of
the fix. The fix is not "correct a typo"; it is "update a fact that had a shelf life and outlived
it", and saying so in the document is what stops the next reader from trusting the number's
existence. A doc that is *wrong* invites a patch; a doc that was *right once* invites an
institution, and only one of those is what a stale count deserves.

**Rule.** Before rewriting a stale fact, find the commit that changed the thing it describes and the
commit that wrote the fact. If they are the same commit, the drift is a review gap at that change
and worth a note there; if they are far apart, the fact simply aged out. Either way, write down what
the fact *is* — a pointer to the source — rather than only restating it, so the next reader has
somewhere to check instead of another number to trust.

## 37. Correcting a document can leave the correction stale in the same edit

Fixing the README's "5-min auto-stop" made the *warning about it* stale. `CLAUDE.md` carried a
section headed "Stale sources — don't trust these" whose first bullet was precisely "`README.md`
lags the code: it says "5-min auto-stop" … and version `1.6.2`". The moment the README was corrected
that bullet described a file that no longer had the defect — a false alarm instructing every future
agent to distrust a document that was by then accurate.

The same edit also exposed a second one nobody had noticed: `AGENTS.md` stated the version as
`1.6.3` / `versionCode 16`, while `app/build.gradle.kts` says `1.6.4` / `17`. So the two agent
guides had diverged from each other *and* from the code, and only one of the three was being
warned about.

This is the shape LEARNINGS 28 and 29 share: the check's *scope* was wrong. A stale-facts section
scoped to "the README" misses the stale facts in itself, and it is the section most likely to go
stale because its content is a snapshot of what was wrong on the day it was written.

**Rule.** When you fix a fact, grep every document for that fact — including the documents that
warn about facts. A correctness note is itself a claim with a shelf life, and a "don't trust X"
bullet that outlives its cause is worse than no bullet, because it teaches distrust of something
that has been fixed.

## 38. A caveat is a claim too, and it expires like any other

Three ADRs were carrying "not verified, and therefore not claimed" paragraphs about hardware: 0012
that no-one had looked at the four strip heights on a real display, 0013 that the unbounded measure
was unobserved, and 0009 an open question about a finalization sequence. Then the owner used the
build on his device and reported it "working fantastic" — and every one of those paragraphs became a
false statement about the current state of knowledge, in the same direction, at the same moment.

The ADR log had a rule for superseding a *decision* (write a new record, mark the old one), and none
for expiring a *caveat*. So the honest-looking "not verified" lines, which are exactly what makes the
log trustworthy, were the part that rotted — and they rotted into the more damaging of the two
possible errors. A missing caveat understates what was checked; a stale caveat overstates the work
still to do, and it does it in the voice of rigour, which is why nobody re-examines it.

What the fix has to preserve is the distinction inside the claim. A device report settles the
*shape* of a thing — that the strip stretches, that landscape gives height back, that a caption
renders — and does not settle its *values*, because it is one device owned by one person. Writing
"verified" with no qualification would have traded one wrong claim for another. So each of the three
now says what the report settles, what it does not, and which option to reach for if the unobserved
case turns out badly.

**Rule.** When evidence arrives, revisit every caveat that evidence touches, not only the decision it
was about — and split the claim rather than upgrading it wholesale. Say which part is now settled,
which part remains open, and why the report does not reach it (here: one device, its owner, not the
10in). A "not verified" paragraph with no date and no revisit-trigger is a claim that has already
started expiring.

## 39. `nonTransitiveRClass` makes a library's `R` a compile error, not a warning

`SettingsActivity` needed two theme attributes — one for a pill tint, one for an error colour. The
first instinct was the obvious one: `com.google.android.material.R.attr.colorPrimary` and
`androidx.appcompat.R.attr.colorError`. Both failed to compile, and the second failure was the
instructive one: those attributes are *AppCompat's*, so `material.R.attr` was the wrong home for
them even before the classpath question came up.

The cause is `android.nonTransitiveRClass=true` in `gradle.properties`. It is a build-perf default
that keeps a library's `R` class off the *module's* compile classpath: with it on, only this
module's own `R` is resolvable, and every library identifier has to come from somewhere else. What
makes it a trap rather than an obstacle is that the resource itself is still perfectly present at
runtime — `@attr/colorPrimary` resolves fine from XML, and `theme.resolveAttribute` resolves it fine
from Kotlin. Only the *compile-time static reference* is gone. So the code looks wrong (a missing
symbol) for a reason that has nothing to do with what is wrong (a build option), and the fix that
suggests itself — add a dependency, or a fully-qualified import — is not the fix.

The working pattern resolves the attribute **by name**, which is how the merged resource table keys
attributes at runtime anyway, and needs no library `R` at all:

```kotlin
val id = resources.getIdentifier(name, "attr", packageName)
if (id == 0) return FALLBACK
val typed = TypedValue()
if (!theme.resolveAttribute(id, typed, true)) return FALLBACK
return if (typed.resourceId != 0) getColor(typed.resourceId) else typed.data
```

**Rule.** When a library `R` reference fails to compile but the resource exists in the merged table,
check `nonTransitiveRClass` before touching dependencies — and resolve theme attributes by name at
runtime. Keep the string-based lookup to cosmetic values: a name that is misspelled fails at runtime
with the fallback, so no *functional* colour may be resolved that way.

## 40. A toolchain bump is a chain, and the shortest link sets its length

The task was "adopt Material 3 Expressive", which is a one-line theme change. Getting to that line
was Gradle 8.7 → 8.13, AGP 8.7 → 8.11.1, and Kotlin → 2.2.21, and none of the three was a
preference. Material Views 1.14.0 is built with AGP 8.11.1; AGP 8.11 requires Gradle 8.13 and Build
Tools 35.0.0; and **AGP 8.9+ requires Kotlin 2.0.0+**, so the Kotlin bump was welded to the AGP bump
rather than sitting beside it. The Kotlin bump in turn turned `android { kotlinOptions { } }` from a
deprecation into an *error*, moving the JVM target into `kotlin { compilerOptions { } }`.

The reason this is worth recording is not the version numbers — those are facts with a shelf life
and they live in `app/build.gradle.kts`. It is that the *second* instinct was to take the newest
number available: AGP 9.x. That would have been a longer chain for no UI gain, because AGP 9 removes
the `org.jetbrains.kotlin.android` plugin in favour of built-in Kotlin and so restructures every
build file in the module. The correct target was not "newest" but "the version the library was
actually built and tested with" — the newest *fully-supported pair*, which JetBrains' KGP matrix
names explicitly (`2.2.20–2.2.21 → AGP 7.3.1–8.11.1`) rather than leaving to be found by failing.

**Rule.** When a library forces a toolchain bump, resolve the whole chain from each tool's own
compatibility table before writing any of it, and stop at the version the library was built with —
not at the newest published one. A dependency's build pair is a testable fact; "latest" is not.

## 41. A known flake re-run is evidence only when the signature matches exactly

A commit that touched one XML file failed 20 tests, every one of them a Robolectric class, while the
217 non-Robolectric tests passed. The same signature had appeared earlier on a *docs-only* commit,
and a re-run of that commit's identical SHA had gone green — which is what a flake looks like. This
one looked identical and was treated the same way, but "looked identical" is not the check.

The check that is worth keeping is that the failure be character-for-character the known one. Grepping
the failed log for the flake's own shape — `AssertionError at MavenArtifactFetcher.java:129` →
`ExecutionException at AbstractFuture.java:588` → `IOException at HttpURLConnection.java:2059` —
confirmed it, and the commit's diff (`activity_clipboard_history.xml` only; no Kotlin, no test
subject) made a real regression impossible on its face. The upstream issue (robolectric#8205) names
this exactly: `MavenArtifactFetcher` downloads the `android-all` jar at test runtime from outside
Gradle's cache, so a Maven Central blip fails every Robolectric class at once.

What must not become habit is reaching for "it's the flake" from the *shape* of the failure alone —
"20 Robolectric tests, rest green" is also what a genuine Robolectric-breaking change looks like. The
distinguishing test is the signature and the diff, not the count.

I did not ship the documented fix (`robolectric.dependency.dir` pointed at Gradle-resolved jars),
and that abstention is part of this entry. The property is unforgiving in one specific way: when it
is set, Robolectric **never** falls back to downloading, and a missing jar fails *all* Robolectric
tests with `Path is not a file`. The coordinate that has to be pre-placed
(`android-all-instrumented:14-robolectric-<build>-i4`) has a suffix bound to the Robolectric version,
and this machine cannot run Robolectric to verify it (JDK 25, no SDK). A fix that would fail harder
than the flake, unverifiable locally, is not a fix — the flake costs a re-run; a wrong pin costs
every Robolectric test on CI.

**Rule.** Treat a red run as the known flake only when the failure's own signature matches the known
one exactly and the diff cannot plausibly cause it; otherwise reproduce it serially. And do not ship
a flake mitigation you cannot verify on the machine you are on — an unverifiable fix that fails
harder than the flake is worse than the flake.

## 42. A component's internal hierarchy is not its XML, so find its parts by id

The settings redesign shipped three defects that all crashed on tap, and one of them was only found
because a test failed in a way that looked like a test problem. The sheets moved a field into a
dialog by re-parenting it; the wrapper was found by walking up from the `EditText`
(`field.parent as? TextInputLayout`). The test asserted `assertNotNull(field.parent)` after the move
and failed — not because the parent was null, but because it was the wrong view.

`TextInputLayout`'s own reference says so outright: "The actual view hierarchy present under
TextInputLayout is NOT guaranteed to match the view hierarchy as written in XML. As a result, calls
to `getParent()` on children of the TextInputLayout — such as a TextInputEditText — may not return
the TextInputLayout itself, but rather an intermediate View. If you need to access a View directly,
set an `android:id` and use findViewById."

The failure mode is the dangerous kind: the lookup type-checks, compiles, and *almost always works* —
so it reads as correct, and the crash it causes (moving the bare `EditText`, which a `TextInputLayout`
then refuses with `We already have an EditText, can only have one`) looks like a different bug in a
different place. Ids cannot drift this way: a wrong id is a compile error, and a missing view is a
null at the exact call site.

**Rule.** When a component documents that its internal hierarchy is not guaranteed, never navigate
into it by parent or by tag — give each part an id and look it up. A structural assumption that
compiles is not evidence that it holds.

## 43. An untestable environment is a reason to move the logic, not to fake the environment

Launching `SettingsActivity` under Robolectric failed with `KeyStoreException` →
`NoSuchAlgorithmException`: its `SettingsStore` builds an `EncryptedSharedPreferences`, and
Robolectric has no `AndroidKeyStore` (robolectric#1518). The documented workarounds are a fake
`KeyStore`/`KeyGenerator` provider or a injected spy — both a large amount of test-only machinery,
and neither verifiable on a machine where Robolectric cannot run at all.

The move that worked was extraction, and it is the pattern this repository already expects:
`SheetFields` now owns the two rules that crash, and a plain Robolectric test executes seven round
trips against it with no `Activity`, therefore no `SettingsStore`, therefore no KeyStore. The tests
that could not exist became the tests that pin the exact bug — including the repeated open that used
to fail and the attached-destination case.

The other half of this learning is that writing the test was what *found* the remaining bug
(LEARNINGS 42). A test that only failed "because of the environment" was one iteration away from
being abandoned; it was the assertion inside it that was wrong, not the environment.

**Rule.** When a class cannot be instantiated in the test environment, extract the mechanism into
something that can be, and test that — do not build a fake of the environment. And when a test fails,
read *how* it failed before blaming the harness: the assertion may be the thing that is wrong.

## 44. A green test is not evidence until it exercises the failing call

The settings crash was "fixed" twice and shipped twice, and both times CI was green. The first fix
ran against hand-built `LinearLayout`s with `move()`/`restore()` called directly — it never called
`setView`. The second fix changed the same code and kept the same test shape. The device kept
crashing, because the test and the app exercised different call paths: the test proved that *moving*
works, and the bug was in *handing the moved view to a dialog*.

The actual defect was one call further along than the abstraction's boundary: `move()` returned the
wrapper with a parent (the container it had just been put into), and the caller passed that same view
to `setView`, where `AlertController.setupCustomContent` does `custom.addView(customView)`. The
`IllegalStateException: The specified child already has a parent` was identical to the original one,
in the same place, and no test touched it.

What fixed it was making the wrong call *unrepresentable*: `SheetFields.open()` returns a `Sheet`
whose `content` is, by construction, an unattached container, and the moved wrappers are never
exposed. The caller physically cannot pass the wrong view. The test that would have caught the bug is
`assertNull(sheet.content.parent)` — and it only exists because the abstraction was reshaped to have
something to assert on.

Two smaller instances of the same lesson arrived immediately after: the test asserted
`assertSame(wrapper, field.parent)`, which is the very assumption the production fix had just removed
(TextInputLayout's internal hierarchy is not its XML), and it failed for that reason. And the
`Moved` class was `private` inside an `internal` `Sheet`, which does not compile — a whole-CI-round
error that a local build would have shown in a second.

**Rule.** A test that passes is evidence only if it goes through the same call the user's tap goes
through — if it stops one call short of the thing that throws, it proves the part that was never
broken. Prefer reshaping the abstraction so the wrong call cannot be expressed over asserting after
the fact that it was not made. And where a change cannot be compiled locally, expect the compiler
errors to arrive one CI round at a time; budget for that rather than treating each round as a
surprise.
