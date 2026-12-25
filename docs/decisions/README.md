# Architecture decisions

Numbered MADR files: one file per decision, the reasoning that produced it, and
the options that were rejected. `0001-record-decisions-as-madr.md` is the
convention itself.

**This index is checked, not hand-maintained:** `tools/check_docs.py` (run by
`make check`) fails if a file is missing from it, if the numbering has a gap, or
if a file is missing its frontmatter or one of the four MADR sections.

Bug post-mortems and corrections live in [`../LEARNINGS.md`](../LEARNINGS.md)
instead — a decision records a choice, a learning records a correction.

Ported from the SR2 project's decision system. What was kept is the part that
makes the log unable to rot: numbered files, a derived index, and a gate that
proves the two agree.

| # | Decision | Status |
| --- | --- | --- |
| 0001 | [Record decisions as MADR files, and check the index](0001-record-decisions-as-madr.md) | accepted |
| 0002 | [The NODAL plate is drawn, not themed](0002-the-plate-is-drawn-not-themed.md) | accepted |
| 0003 | [The walk's stop tolerance is not the measurement tolerance](0003-two-tolerances-not-one.md) | accepted |
| 0004 | [One committed world, and no light mode](0004-one-committed-world.md) | superseded in part by 0011 |
| 0005 | [Only the gates that can run here; the app is proven on CI](0005-only-the-gate-that-can-run-here.md) | accepted |
| 0006 | [A rolling snapshot release, and a release-variant build that proves the keep rules](0006-rolling-snapshot-and-the-r8-gap.md) | accepted |
| 0007 | [Two lanes instead of a transport bar](0007-two-lanes-not-a-transport-bar.md) | superseded by 0008 |
| 0008 | [Silence commits, not release](0008-silence-commits-not-release.md) | superseded by 0009 |
| 0009 | [One turn per take, and the transcript is a subtitle](0009-one-turn-per-take.md) | accepted |
| 0010 | [The text block's height is budgeted, not guessed](0010-the-text-block-is-budgeted.md) | accepted |
| 0011 | [The plate gets a light variant, as a second material](0011-the-plate-under-light.md) | accepted |
| 0012 | [The tablet strip is capped and centred, and landscape is its own folder](0012-the-strip-on-a-tablet.md) | superseded in part by 0013 |
| 0013 | [The strip fills its window](0013-the-strip-fills-its-window.md) | accepted |
| 0014 | [The app surface becomes an instrument panel](0014-the-app-surface-is-an-instrument-panel.md) | accepted |
| 0015 | [Window size classes size the column and the sheet](0015-window-size-classes-size-the-column-and-sheet.md) | accepted |
