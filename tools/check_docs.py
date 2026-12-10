#!/usr/bin/env python3
"""Conformance check for docs/decisions — ported from the SR2 project.

A decision log is only useful if it cannot rot. This fails the build when:

  * the numbering has a gap (0001, 0002, 0004 -> fail)
  * a filename is not NNNN-kebab-title.md
  * a file is missing its frontmatter, or `status` is not in the allowed set
  * a file is missing any of the four MADR sections
  * docs/decisions/README.md does not list a file (or lists one that is gone)
  * docs/LEARNINGS.md, when present, has broken numbering or a lost tail

The index is therefore a DERIVED artefact with a proof, not a second source of
truth maintained by hand.

Adapted from SR2's tools/check_docs.py. Dropped there: the Apps Script checks
(.clasp.json script id, tools/deploy.json sheet id, README anchor/link audit)
because this repo has none of those files. Kept: everything that protects the
decision log itself.

    python3 tools/check_docs.py
"""

from __future__ import annotations

import os
import re
import sys

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DIR = os.path.join(REPO, "docs", "decisions")
INDEX = os.path.join(DIR, "README.md")

STATUSES = {"proposed", "accepted", "rejected", "deprecated", "superseded"}
SECTIONS = [
    "## Context and Problem Statement",
    "## Decision Drivers",
    "## Considered Options",
    "## Decision Outcome",
]
NAME_RE = re.compile(r"^(\d{4})-([a-z0-9]+(?:-[a-z0-9]+)*)\.md$")


def check_decision_log(failures: list[str]) -> None:
    if not os.path.isdir(DIR):
        failures.append("no docs/decisions directory")
        return

    files = sorted(f for f in os.listdir(DIR) if f.endswith(".md") and f != "README.md")
    if not files:
        failures.append("docs/decisions has no decision records")
        return

    numbers: list[int] = []
    for name in files:
        m = NAME_RE.match(name)
        if not m:
            failures.append(f"{name}: filename must be NNNN-kebab-title.md")
            continue
        numbers.append(int(m.group(1)))

        with open(os.path.join(DIR, name), encoding="utf-8") as fh:
            text = fh.read()

        if not text.startswith("---\n"):
            failures.append(f"{name}: missing YAML frontmatter")
        else:
            fm = text.split("---", 2)[1]
            for key in ("status", "date", "deciders"):
                if not re.search(rf"^{key}:", fm, re.M):
                    failures.append(f"{name}: frontmatter missing '{key}'")
            status = re.search(r"^status:\s*(\S+)", fm, re.M)
            if status and status.group(1) not in STATUSES:
                failures.append(
                    f"{name}: status '{status.group(1)}' not one of {sorted(STATUSES)}"
                )

        for section in SECTIONS:
            if section not in text:
                failures.append(f"{name}: missing section '{section}'")

    if numbers:
        expected = list(range(1, max(numbers) + 1))
        if numbers != expected:
            missing = sorted(set(expected) - set(numbers))
            failures.append(
                f"numbering has a gap: missing {['%04d' % n for n in missing]}"
            )

    if not os.path.isfile(INDEX):
        failures.append("docs/decisions/README.md (the index) is missing")
        return

    with open(INDEX, encoding="utf-8") as fh:
        index = fh.read()

    for f in files:
        if f"({f})" not in index:
            failures.append(f"docs/decisions/README.md does not list {f}")
    for referenced in re.findall(r"\((\d{4}-[a-z0-9-]+\.md)\)", index):
        if referenced not in files:
            failures.append(
                f"docs/decisions/README.md lists a missing file: {referenced}"
            )


def check_learnings(failures: list[str]) -> None:
    """LEARNINGS gets the same treatment as the decision log.

    It is a numbered, append-only artefact, so contiguity is checkable. The tail
    check exists because an entry can lose its closing paragraph while the
    numbering stays perfect — that happened repeatedly in SR2 while appending.
    Entries end with a bolded **Rule.** paragraph, so the file can answer
    "does this entry still have one" without a human reading it. Entries that
    predate the convention are exempt by number, and the exemption is named here
    rather than implied: rewriting an old post-mortem to satisfy a new gate would
    be editing the record, which is what the file exists not to do.
    """
    learnings = os.path.join(REPO, "docs", "LEARNINGS.md")
    if not os.path.isfile(learnings):
        return  # optional; this repo does not ship one yet

    with open(learnings, encoding="utf-8") as fh:
        lt = fh.read()
    if not lt.startswith("# Learnings"):
        failures.append("docs/LEARNINGS.md must start with its own '# Learnings' title")
        return

    entries = [int(n) for n in re.findall(r"^#{1,4}\s+(\d+)\.", lt, re.M)]
    if not entries:
        failures.append("docs/LEARNINGS.md has no numbered entries")
        return
    if entries != list(range(1, len(entries) + 1)):
        failures.append(
            "docs/LEARNINGS.md numbering must be contiguous from 1: got "
            + ", ".join(str(n) for n in entries[:14])
            + ("..." if len(entries) > 14 else "")
        )

    rule_exempt: set[int] = set()
    blocks = re.split(r"^#{1,4}\s+(\d+)\.\s", lt, flags=re.M)
    # blocks = [preamble, n1, body1, n2, body2, ...]
    for i in range(1, len(blocks) - 1, 2):
        num = int(blocks[i])
        if num in rule_exempt:
            continue
        if "**Rule.**" not in blocks[i + 1]:
            failures.append(
                f"docs/LEARNINGS.md entry {num} has no closing **Rule.** paragraph - "
                "an entry was probably inserted before it, or lost its tail"
            )


def main() -> int:
    failures: list[str] = []
    check_decision_log(failures)
    check_learnings(failures)

    if failures:
        print("docs gate FAILED:")
        for f in failures:
            print(f"  - {f}")
        return 1
    print("docs gate passed: decision log and learnings are conformant")
    return 0


if __name__ == "__main__":
    sys.exit(main())
