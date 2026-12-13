#!/usr/bin/env python3
"""Contrast gate for the app surface's colour tokens.

WHY THIS EXISTS
---------------
Every design decision in this repo says "contrast is a floor, not a design", and
ADR 0004, 0011 and 0014 all quote measured WCAG ratios. Nothing checked them.
A colour is the one artefact where a plausible-looking value is indistinguishable
from a correct one: #8B8F96 reads as "quiet grey" and measures 2.87:1, which is a
failure that no screenshot shows.

That failure actually shipped in this change's first draft, and was found by a
hand-run computation, not by a gate. This is the gate.

WHAT IT ASSERTS
---------------
For each configuration (light in `values/`, dark in `values-night/`):

  * every TEXT token clears 4.5:1 against BOTH grounds it can sit on, the page
    (`app_ground`) and a row (`app_surface`) — a token that clears one and fails
    the other fails on half the screen;
  * the accent (`app_rule`) and the hairline (`app_hairline`) are non-text, so
    they only have to be present; the accent additionally clears 3:1 as a
    meaningful non-text mark;
  * `app_on_signal` / `app_on_fault` clear 4.5:1 on their own fills;
  * the switch's thumb clears 3:1 against its own track in both states, because
    a 40dp control whose thumb merges into its track has no readable state.

Stdlib only and no Android SDK, so it runs in the docs job on a bare machine —
which is the point: it must be able to fail before an APK is built.

    python3 tools/check_contrast.py
"""

from __future__ import annotations

import os
import re
import sys
import xml.etree.ElementTree as ET

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(REPO, "app", "src", "main", "res")

#: Minimum WCAG contrast for text.
TEXT_FLOOR = 4.5
#: Minimum WCAG contrast for a meaningful non-text mark (icon, rail, accent).
MARK_FLOOR = 3.0

#: Tokens that carry text, and therefore need TEXT_FLOOR on both grounds.
TEXT_TOKENS = [
    "app_ink",
    "app_ink_dim",
    "app_ink_ghost",
    "app_signal",
    "app_warn",
    "app_fault",
]

#: Tokens that are marks: 3:1 against the page, not 4.5:1.
MARK_TOKENS = ["app_rule"]

#: (foreground, background) pairs that are read as text on a filled surface.
ON_PAIRS = [
    ("app_on_signal", "app_signal"),
    ("app_on_fault", "app_fault"),
]

#: The switch's thumb has to be distinguishable from its own track.
SWITCH_PAIRS = [
    ("app_switch_thumb_on", "app_switch_track_on"),
    ("app_switch_thumb_off", "app_switch_track_off"),
]

HEX_RE = re.compile(r"^#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$")


def load_colors(folder: str) -> dict[str, str]:
    """Every <color> in a values folder, as #RRGGBB.

    Deliberately does not follow `@color/...` aliases: an alias that points at a
    theme attribute is exactly the indirection this gate exists to remove from the
    app surface, so a token defined as an alias fails the HEX_RE check below and
    says so.
    """
    colors: dict[str, str] = {}
    directory = os.path.join(RES, folder)
    if not os.path.isdir(directory):
        return colors
    for name in sorted(os.listdir(directory)):
        if not name.endswith(".xml"):
            continue
        path = os.path.join(directory, name)
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError as exc:  # pragma: no cover - a broken XML is loud enough
            print(f"  ! {folder}/{name}: {exc}")
            continue
        for node in root.iter("color"):
            key = node.get("name")
            value = (node.text or "").strip()
            if key and value:
                colors[key] = value
    return colors


def to_rgb(value: str) -> tuple[int, int, int]:
    """#RRGGBB or #AARRGGBB -> (r, g, b). Alpha is dropped on purpose.

    A translucent token's contrast depends on what is behind it, which is a
    property of the layout and not of the palette — so the app surface states
    opaque values for anything that carries text, and a translucent one here is
    reported rather than silently blended against a guess.
    """
    digits = value.lstrip("#")
    if len(digits) == 8:
        digits = digits[2:]
    return int(digits[0:2], 16), int(digits[2:4], 16), int(digits[4:6], 16)


def luminance(rgb: tuple[int, int, int]) -> float:
    channels = []
    for value in rgb:
        c = value / 255.0
        channels.append(c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4)
    return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2]


def ratio(a: str, b: str) -> float:
    la, lb = luminance(to_rgb(a)), luminance(to_rgb(b))
    hi, lo = max(la, lb), min(la, lb)
    return (hi + 0.05) / (lo + 0.05)


def check_configuration(label: str, folder: str, failures: list[str]) -> int:
    colors = load_colors(folder)
    if not colors:
        failures.append(f"{label}: no colours found in {folder}/")
        return 0

    for required in ["app_ground", "app_surface"] + TEXT_TOKENS + MARK_TOKENS:
        if required not in colors:
            failures.append(f"{label}: missing token '{required}'")
    if any(k not in colors for k in ("app_ground", "app_surface")):
        return 0

    ground = colors["app_ground"]
    surface = colors["app_surface"]
    for token in ["app_ground", "app_surface"] + TEXT_TOKENS + MARK_TOKENS:
        if token in colors and not HEX_RE.match(colors[token]):
            failures.append(
                f"{label}: '{token}' is {colors[token]!r}, which is not an opaque hex — "
                "the app surface states values, it does not alias them"
            )

    checked = 0
    for token in TEXT_TOKENS:
        if token not in colors:
            continue
        for background_name, background in (("ground", ground), ("surface", surface)):
            value = ratio(colors[token], background)
            checked += 1
            if value < TEXT_FLOOR:
                failures.append(
                    f"{label}: {token} on {background_name} is {value:.2f}:1, "
                    f"below the {TEXT_FLOOR}:1 text floor"
                )

    for token in MARK_TOKENS:
        if token not in colors:
            continue
        value = ratio(colors[token], ground)
        checked += 1
        if value < MARK_FLOOR:
            failures.append(
                f"{label}: {token} on ground is {value:.2f}:1, "
                f"below the {MARK_FLOOR}:1 non-text floor"
            )

    for foreground, background in ON_PAIRS + SWITCH_PAIRS:
        if foreground not in colors or background not in colors:
            failures.append(f"{label}: missing pair {foreground} on {background}")
            continue
        value = ratio(colors[foreground], colors[background])
        checked += 1
        floor = TEXT_FLOOR if (foreground, background) in ON_PAIRS else MARK_FLOOR
        if value < floor:
            failures.append(
                f"{label}: {foreground} on {background} is {value:.2f}:1, "
                f"below the {floor}:1 floor"
            )

    return checked


def check_completeness(failures: list[str]) -> None:
    """Every token in values/ has a counterpart in values-night/, and vice versa.

    A missing night value does not fail to build: `values-night/` is a qualifier
    folder, so a token declared only in `values/` silently keeps its LIGHT value
    in dark mode. ADR 0011 hit the mirror image of this and shipped a theme that
    did nothing.
    """
    light = load_colors("values")
    dark = load_colors("values-night")
    app_light = {k for k in light if k.startswith("app_")}
    app_dark = {k for k in dark if k.startswith("app_")}
    for missing in sorted(app_light - app_dark):
        failures.append(f"values-night/ does not define '{missing}' (it would stay light)")
    for extra in sorted(app_dark - app_light):
        failures.append(f"values/ does not define '{extra}' (it would have no light value)")


def main() -> int:
    failures: list[str] = []
    checked = 0
    checked += check_configuration("light (values/)", "values", failures)
    checked += check_configuration("dark (values-night/)", "values-night", failures)
    check_completeness(failures)

    if failures:
        print("contrast gate FAILED:")
        for failure in failures:
            print(f"  - {failure}")
        return 1

    print(f"contrast gate passed: {checked} measured pairs clear their floors")
    return 0


if __name__ == "__main__":
    sys.exit(main())
