---
status: accepted
date: 2026-12-10
deciders: owner, agent
---

# Record decisions as MADR files, and check the index

## Context and Problem Statement

This repo already has two instruction files (`AGENTS.md`, `CLAUDE.md`) and a design
concept, but nothing recording **why** a choice was made. The NODAL redesign moved
several load-bearing decisions into the codebase in one pass — a Canvas plate instead
of a themed view, a dark-only palette, two different tolerances in the same policy —
and each one is the kind of choice a future session will want to reverse without
knowing what it cost.

A decision log is only worth having if it cannot rot. A hand-maintained index in a
growing repo drifts within weeks: files get added without a line, entries get
renumbered, the table of contents starts lying.

## Decision Drivers

* **The reasoning is the expensive part, not the code.** Any future session can read
  `NodalModePolicy.kt` and see what the tolerances are; only this log can say why there
  are two.
* **A log nobody checks is a log that is wrong.** Contiguity, filenames, frontmatter and
  section presence are all mechanical, so they should be proven mechanically and never
  by review.
* **The index must be derived, not parallel.** Two sources of truth for "which decisions
  exist" is the failure mode the gate exists to prevent.
* **The convention has to be an entry itself.** Otherwise the first decision about the
  decision log is invisible.

## Considered Options

1. **A single `DECISIONS.md` with everything appended.** Rejected: it becomes a
   thousand-line file inside a month, every change conflicts, and individual decisions
   cannot be linked or superseded cleanly.
2. **Numbered MADR files with a hand-written index.** Rejected: the index is the part
   that rots, and nothing would catch it.
3. **Numbered MADR files with a checked index.** Chosen. Ported from the SR2 project,
   which runs this exact gate over a 55-entry log.
4. **ADR tooling (`adr-tools` and friends) with generated indexes.** Rejected as
   unnecessary weight: the whole mechanism is one Python file and a `make` target, and
   it stays readable.

## Decision Outcome

* **One file per decision, `docs/decisions/NNNN-kebab-title.md`**, numbered
  contiguously from `0001`. Numbers are never reused and never renumbered.
* **Frontmatter carries `status`, `date` and `deciders`.** `status` is one of
  `proposed`, `accepted`, `rejected`, `deprecated`, `superseded`.
* **Four MADR sections are mandatory**: Context and Problem Statement, Decision Drivers,
  Considered Options, Decision Outcome. `Consequences` and `Verified` are expected when
  they apply, and are where the honest limits go.
* **A superseded decision is marked, not deleted.** `0002` in SR2's log is superseded by
  `0028` and still present; the record of having been wrong is the point.
* **The index is checked against the directory in both directions** — an unlisted file
  fails, and an entry pointing at a missing file fails.
* **Corrections go to `docs/LEARNINGS.md`, not here.** A decision records a choice; a
  learning records a correction. Keeping them separate is what stops a decision being
  quietly rewritten after the fact.

## Consequences

* **A reversal now needs to argue with its own history.** The tolerances in `0003` exist
  because a single tolerance was wrong in a way that took a measurement harness to see;
  a future session that merges them will read that first.
* **Adding a decision costs one file and one index line**, and forgetting the index line
  fails `make check` rather than being noticed next quarter.
* **The gate only checks form, never substance.** It proves a decision has a "Considered
  Options" heading; it cannot prove the options were real. That limit is why the
  decisions are written to be read rather than to satisfy the checker.
* **`make check` now depends on Python 3**, which the build does not otherwise need.

## Verified

* `python3 tools/check_docs.py` fails on each condition it claims to catch — a gap in the
  numbering, a filename without the `NNNN-` prefix, missing frontmatter, a missing MADR
  section, an unlisted file, and an index entry naming a file that is gone. Each was
  exercised by breaking it deliberately and watching the gate name the file.
* The index listing all four entries and no others was confirmed by the same run.
* The port from SR2 dropped the checks that read `.clasp.json`, `tools/deploy.json` and
  `README.md` anchors, because this repo has none of those files. Dropping them is why
  the checker here is shorter than its source.

## References

* SR2 `docs/decisions/README.md` and `tools/check_docs.py` — the system this was ported
  from, including its 55-entry log and the same conformance gate
* ADR 0003 — the two tolerances, an example of a decision whose reasoning is not
  recoverable from the code alone
