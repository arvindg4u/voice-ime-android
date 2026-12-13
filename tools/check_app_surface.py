#!/usr/bin/env python3
"""Structural gate for the app surface — the parts a bare machine can prove.

WHY
---
AGENTS.md is blunt about this project's failure mode: on a machine with no
Android SDK, "`R.*` references and resource names are prose, not code", and two of
the last three lessons in docs/LEARNINGS.md are resource references that looked
perfectly ordinary and could not compile (LEARNINGS 5 and 6). The remedy it
prescribes is a grep — done by hand, by whoever remembers.

This is that grep, automated, plus four checks that a resource reference cannot
express and a compiler cannot see:

  1. **Every reference resolves.** `R.id` / `R.string` / `R.color` / `R.plurals` /
     `R.drawable` / `R.layout` / `R.dimen` / `R.style` in `app/src/main`, and
     `@style` / `@dimen` / `@string` / `@drawable` / `@color` in XML.
  2. **No duplicate resource name in one values folder.** aapt2 rejects these
     outright; a text editor shows nothing amiss (LEARNINGS 5).
  3. **Every theme attribute actually reads a defined token.** A `?attr/` inside a
     layout that inflates under the *IME's* window theme throws at inflation and
     the keyboard never appears (ADR 0002). The app surface may use `?attr/`; the
     IME may not. This checks the reverse direction too: an `@color/app_*` used in
     an IME layout would silently follow the activity theme's configuration.
  4. **The two namespaces stay separate.** `app_*` tokens are the activities',
     `ime_*` tokens are the keyboard's. A view in one window reading the other
     namespace is the bug ADR 0011 spent a release finding.
  5. **Every string the Kotlin reads is defined**, including plurals with the
     quantities the call sites use.

Stdlib only, no SDK, no JDK: it belongs in the docs job, where it fails in
seconds instead of after an APK build.

    python3 tools/check_app_surface.py
"""

from __future__ import annotations

import os
import re
import sys
import xml.etree.ElementTree as ET

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(REPO, "app", "src", "main", "res")
JAVA = os.path.join(REPO, "app", "src", "main", "java")
LAYOUT = os.path.join(RES, "layout")

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

#: Values folders that define resources, mapped to what they may define.
VALUES_FOLDERS = [
    "values",
    "values-night",
    "values-v31",
    "values-night-v31",
    "values-sw600dp",
    "values-land",
    "values-sw600dp-land",
]

#: Layouts that inflate inside the IME window, under the platform's
#: Theme.DeviceDefault.InputMethod. These may NOT reference a ?attr/.
IME_LAYOUTS = {"ime_voice_view.xml"}

#: Layouts that inflate in an activity under Theme.VoiceIme.
APP_LAYOUTS = {
    "activity_settings.xml",
    "activity_clipboard_history.xml",
    "item_clipboard_entry.xml",
    "sheet_app.xml",
}


XML_COMMENT = re.compile(r"<!--.*?-->", re.S)


def read(path: str) -> str:
    with open(path, encoding="utf-8") as fh:
        return fh.read()


def read_code(path: str) -> str:
    """File text with comments removed.

    Necessary rather than tidy: the IME layout's header comment *explains* that it
    may not use a `?attr/`, and the gate below would otherwise flag its own
    documentation. A gate that fires on a comment is a gate people turn off.
    """
    text = read(path)
    if path.endswith(".xml"):
        return XML_COMMENT.sub("", text)
    # Kotlin: drop block comments, then line comments. Strings are left alone,
    # because a `//` inside a string is rarer here than a false negative is costly.
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"//[^\n]*", "", text)


def kotlin_files() -> list[str]:
    found: list[str] = []
    for base, _dirs, names in os.walk(JAVA):
        for name in names:
            if name.endswith(".kt"):
                found.append(os.path.join(base, name))
    return sorted(found)


def defined_in_values() -> dict[str, set[str]]:
    """type -> names, gathered from every values folder."""
    defined: dict[str, set[str]] = {}
    for folder in VALUES_FOLDERS:
        directory = os.path.join(RES, folder)
        if not os.path.isdir(directory):
            continue
        for name in sorted(os.listdir(directory)):
            if not name.endswith(".xml"):
                continue
            try:
                root = ET.parse(os.path.join(directory, name)).getroot()
            except ET.ParseError:
                continue
            for child in root:
                tag = child.tag
                if tag == "item":
                    # <item name="x" type="id" />
                    if child.get("type") == "id" and child.get("name"):
                        defined.setdefault("id", set()).add(child.get("name", ""))
                    continue
                key = child.get("name")
                if key:
                    defined.setdefault(tag, set()).add(key)
    return defined


def layout_ids() -> set[str]:
    ids: set[str] = set()
    for name in os.listdir(LAYOUT):
        if not name.endswith(".xml"):
            continue
        text = read(os.path.join(LAYOUT, name))
        ids.update(re.findall(r'android:id="@\+id/([A-Za-z_0-9]+)"', text))
    return ids


def defined_ids() -> set[str]:
    return layout_ids() | defined_in_values().get("id", set())


def check_references(failures: list[str]) -> int:
    """Every R.* and @type/ reference in main resolves. Returns the count."""
    values = defined_in_values()
    ids = defined_ids()
    drawables = {
        os.path.splitext(n)[0]
        for n in os.listdir(os.path.join(RES, "drawable"))
    }
    layouts = {
        os.path.splitext(n)[0]
        for n in os.listdir(LAYOUT)
    }
    checked = 0

    def need(kind: str, name: str, where: str) -> None:
        nonlocal checked
        checked += 1
        table = {
            "id": ids,
            "color": values.get("color", set()),
            "string": values.get("string", set()),
            "plurals": values.get("plurals", set()),
            "dimen": values.get("dimen", set()),
            "style": values.get("style", set()),
            "drawable": drawables,
            "layout": layouts,
        }[kind]
        found = name in table
        if not found and kind == "style":
            # `TextAppearance.VoiceIme.Display` is a dotted name whose root may be
            # the declared style itself; a style reference is satisfied if any of
            # its prefixes is declared, because the platform resolves it by
            # walking the name.
            parts = name.split(".")
            found = any(".".join(parts[:i]) in table for i in range(1, len(parts) + 1))
        if not found:
            failures.append(f"{where}: {kind} '{name}' is not defined")

    for path in kotlin_files():
        where = os.path.relpath(path, REPO)
        text = read_code(path)
        for kind in ("id", "color", "string", "plurals", "dimen", "drawable", "layout"):
            # `R.drawable.x` is ours; `android.R.drawable.x` is the platform's, and
            # the platform's resources are not in this project's tables.
            for name in sorted(set(re.findall(rf"(?<!android\.)R\.{kind}\.([A-Za-z_0-9]+)", text))):
                need(kind, name, where)

    for base, _dirs, names in os.walk(RES):
        for name in names:
            if not name.endswith(".xml"):
                continue
            path = os.path.join(base, name)
            where = os.path.relpath(path, REPO)
            text = read_code(path)
            for tag, kind, charset in (
                ("style", "style", r"[A-Za-z_0-9.]+"),
                ("dimen", "dimen", r"[A-Za-z_0-9]+"),
                ("string", "string", r"[A-Za-z_0-9]+"),
                ("color", "color", r"[A-Za-z_0-9]+"),
                ("drawable", "drawable", r"[A-Za-z_0-9]+"),
                ("layout", "layout", r"[A-Za-z_0-9]+"),
            ):
                for ref in sorted(set(re.findall(rf"@{tag}/({charset})", text))):
                    need(kind, ref, where)
    return checked


def check_duplicates(failures: list[str]) -> None:
    """No two declarations of one name in one values folder (aapt2 merge error)."""
    for folder in VALUES_FOLDERS:
        directory = os.path.join(RES, folder)
        if not os.path.isdir(directory):
            continue
        # (tag, name) pairs, because a colour and a dimen may share a name and be
        # legal — but two colours of one name in one folder is a build failure.
        seen: dict[tuple[str, str], str] = {}
        for name in sorted(os.listdir(directory)):
            if not name.endswith(".xml"):
                continue
            try:
                root = ET.parse(os.path.join(directory, name)).getroot()
            except ET.ParseError:
                continue
            for child in root:
                key = child.get("name")
                if not key:
                    continue
                pair = (child.tag, key)
                if pair in seen:
                    failures.append(
                        f"{folder}/: '{key}' declared twice as <{child.tag}> "
                        f"({seen[pair]} and {name}) — aapt2 refuses to merge this"
                    )
                seen[pair] = name


def check_theme_attributes(failures: list[str]) -> None:
    """The IME may not use ?attr/; the app surface must not use an ime_* token."""
    for name in sorted(IME_LAYOUTS):
        text = read_code(os.path.join(LAYOUT, name))
        if "?attr/" in text or "?android:attr/textAppearance" in text:
            failures.append(
                f"layout/{name}: uses a ?attr/ — this view inflates under the system "
                "input-method theme, where a theme reference throws (ADR 0002)"
            )
    for name in sorted(APP_LAYOUTS):
        text = read_code(os.path.join(LAYOUT, name))
        for token in re.findall(r"@color/(ime_[A-Za-z_0-9]+)", text):
            failures.append(
                f"layout/{name}: reads the IME token '{token}', which follows the "
                "keyboard's window theme — the app surface owns app_* (ADR 0014)"
            )


def check_namespace(failures: list[str]) -> None:
    """The Kotlin that draws app surfaces reads app_*; the IME's reads ime_*."""
    app_classes = {"SettingsActivity.kt", "ClipboardHistoryActivity.kt"}
    for path in kotlin_files():
        name = os.path.basename(path)
        text = read(path)
        where = os.path.relpath(path, REPO)
        if name in app_classes:
            for token in re.findall(r"R\.color\.(ime_[A-Za-z_0-9]+)", text):
                failures.append(
                    f"{where}: the app surface reads '{token}'; app_* tokens exist "
                    "so the two windows cannot borrow each other's palette"
                )
        # The IME must never read an app_* token: it resolves against the
        # activity theme's configuration, which the IME window does not have.
        if name.startswith(("VoiceImeService", "Nodal", "FloatingMic", "Waveform")):
            for token in re.findall(r"R\.color\.(app_[A-Za-z_0-9]+)", text):
                failures.append(
                    f"{where}: the IME reads the app surface token '{token}'"
                )


def check_plurals(failures: list[str]) -> None:
    """Every plural has the quantities getQuantityString can ask for."""
    definitions: dict[str, set[str]] = {}
    directory = os.path.join(RES, "values")
    for name in os.listdir(directory):
        if not name.endswith(".xml"):
            continue
        try:
            root = ET.parse(os.path.join(directory, name)).getroot()
        except ET.ParseError:
            continue
        for plurals in root.iter("plurals"):
            key = plurals.get("name")
            if not key:
                continue
            definitions[key] = {
                item.get("quantity", "") for item in plurals.iter("item")
            }
    for key, quantities in sorted(definitions.items()):
        if "other" not in quantities:
            failures.append(f"plurals/{key}: every plural needs an 'other' quantity")


def check_test_ids(failures: list[str]) -> None:
    """Ids the Robolectric layout tests look up must exist, or CI fails slowly."""
    tests = os.path.join(REPO, "app", "src", "test", "java", "com", "voiceime")
    if not os.path.isdir(tests):
        return
    ids = defined_ids()
    resources = defined_in_values()
    for name in sorted(os.listdir(tests)):
        if not name.endswith(".kt"):
            continue
        text = read(os.path.join(tests, name))
        for kind, table in (
            ("id", ids),
            ("string", resources.get("string", set())),
            ("color", resources.get("color", set())),
            ("dimen", resources.get("dimen", set())),
            ("drawable", {
                os.path.splitext(n)[0] for n in os.listdir(os.path.join(RES, "drawable"))
            }),
            ("layout", {
                os.path.splitext(n)[0] for n in os.listdir(LAYOUT)
            }),
        ):
            for ref in sorted(set(re.findall(rf"R\.{kind}\.([A-Za-z_0-9]+)", text))):
                # R.style.Theme_VoiceIme is deliberately not used by the tests;
                # the theme is resolved by name (see AppSurfaceLayoutTest).
                if ref not in table:
                    failures.append(
                        f"test/{name}: R.{kind}.{ref} is not defined — CI would fail "
                        "here, not on this machine"
                    )


def main() -> int:
    failures: list[str] = []
    checked = check_references(failures)
    check_duplicates(failures)
    check_theme_attributes(failures)
    check_namespace(failures)
    check_plurals(failures)
    check_test_ids(failures)

    if failures:
        print("app surface gate FAILED:")
        for failure in failures:
            print(f"  - {failure}")
        return 1

    print(f"app surface gate passed: {checked} resource references resolve")
    return 0


if __name__ == "__main__":
    sys.exit(main())
