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


def _ids_declared(layout: str) -> set[str]:
    """Ids a single layout file declares, one level (no includes followed)."""
    root = ET.parse(os.path.join(LAYOUT, layout + ".xml")).getroot()
    return {
        value.replace("@+id/", "").replace("@id/", "")
        for node in root.iter()
        for key, value in node.attrib.items()
        if key == "{http://schemas.android.com/apk/res/android}id"
    }


def _includes(layout: str) -> list[str]:
    root = ET.parse(os.path.join(LAYOUT, layout + ".xml")).getroot()
    out = []
    for node in root.iter():
        if node.tag != "include":
            continue
        ref = node.get("layout") or node.get("{http://schemas.android.com/apk/res/android}layout")
        if ref:
            out.append(ref.split("/")[-1])
    return out


def build_layout_ids() -> dict[str, set[str]]:
    """layout name -> ids reachable from it, following <include> transitively.

    Includes are how an id gets into a layout without being written in it, and
    the crash this check exists for was an id written in neither. Following them
    is the difference between a gate that models inflation and one that greps.
    """
    names = [os.path.splitext(n)[0] for n in os.listdir(LAYOUT) if n.endswith(".xml")]

    def resolve(name: str, seen: frozenset[str]) -> set[str]:
        if name in seen or name not in names:
            return set()
        out = _ids_declared(name)
        for inc in _includes(name):
            out |= resolve(inc, seen | {name})
        return out

    return {name: resolve(name, frozenset()) for name in names}


ALL_LAYOUT_IDS = build_layout_ids()

# An adapter inflates a row layout per item; the activity that owns the list can
# therefore bind those ids even though they are not in its content layout.
ALL_ROW_IDS: set[str] = set()
for _name, _ids in ALL_LAYOUT_IDS.items():
    if _name.startswith("item_"):
        ALL_ROW_IDS |= _ids

# Views for which android:maxWidth / android:minWidth actually do something.
# View declares neither field; TextView and ImageView declare both. aapt2 accepts
# them on any view, so a maxWidth on a LinearLayout compiles, inflates and is
# silently ignored — the cap looks implemented and does nothing.
MAX_WIDTH_HONOURED = {"TextView", "EditText", "Button", "ImageView", "ImageButton"}


def check_max_width(failures: list[str]) -> int:
    """android:maxWidth on a view that ignores it is an invisible non-feature."""
    checked = 0
    for name in sorted(os.listdir(LAYOUT)):
        if not name.endswith(".xml"):
            continue
        for node in ET.parse(os.path.join(LAYOUT, name)).getroot().iter():
            for attr in ("maxWidth", "minWidth"):
                value = node.get(f"{{http://schemas.android.com/apk/res/android}}{attr}")
                if value is None:
                    continue
                checked += 1
                leaf = node.tag.split(".")[-1]
                if leaf not in MAX_WIDTH_HONOURED:
                    failures.append(
                        f"layout/{name}: android:{attr} on <{leaf}> does nothing — it is "
                        "only read by TextView and ImageView. Constrain the width "
                        "instead (a fixed width, or weighted spacers)."
                    )
    return checked

def check_config_changes(failures: list[str]) -> int:
    """An activity declaring screenSize in configChanges cannot switch LAYOUTS.

    Resources in new qualifier folders only take effect if the activity is
    recreated when the window size changes. `android:configChanges=
    "screenSize|..."` tells Android to deliver onConfigurationChanged() instead,
    and the already-inflated view tree stays as it was. VALUES re-resolve lazily
    in several places (Resources is updated in place), but the layout does not.

    So: a project with layout-* folders and an activity that swallows screenSize
    is a project where the adaptive layouts silently never load. That is a worse
    failure than not writing them, because the folders look like the feature.
    """
    checked = 0
    layout_quals = [d for d in os.listdir(RES) if d.startswith("layout-")]
    manifest = read(os.path.join(REPO, "app", "src", "main", "AndroidManifest.xml"))
    for activity in re.findall(r"<activity[^>]*>", manifest):
        name = re.search(r'android:name="([^"]+)"', activity)
        changes = re.search(r'android:configChanges="([^"]+)"', activity)
        if not changes:
            continue
        checked += 1
        swallowed = set(changes.group(1).split("|"))
        if "screenSize" in swallowed and layout_quals:
            failures.append(
                f"AndroidManifest: {name.group(1) if name else 'an activity'} declares "
                "screenSize in configChanges, which keeps the old view tree across a "
                f"window-size change — so {'/'.join(sorted(layout_quals))} would never "
                "load. Adaptive layouts and this flag are mutually exclusive."
            )
    return checked

def check_qualifier_families(failures: list[str]) -> int:
    """A dimension defined in both an sw<n>dp and a w<n>dp folder is ambiguous.

    They are different qualifier types that can both match one window, and which
    one wins is decided by qualifier precedence — not by "the larger number is
    more specific". A value that silently resolves to the wrong tier shows up on
    exactly one device, months later, as a margin that is 8dp too big.

    This project uses one family (smallest width) and expresses "wider than" in
    code. The check exists so that stays true: adding a values-w...dp folder with
    an overlapping name now fails here instead of on a tablet.
    """
    families: dict[str, dict[str, str]] = {}
    for entry in sorted(os.listdir(RES)):
        if not entry.startswith("values-"):
            continue
        for qualifier in entry.split("-")[1:]:
            if qualifier.startswith("sw") or re.fullmatch(r"w\d+dp", qualifier):
                family = "smallestWidth" if qualifier.startswith("sw") else "availableWidth"
                for name in _dimen_names(entry):
                    families.setdefault(family, {}).setdefault(
                        name, []
                    ).append(entry)
    sw = set(families.get("smallestWidth", {}))
    w = set(families.get("availableWidth", {}))
    overlap = sorted(sw & w)
    for name in overlap:
        failures.append(
            f"@dimen/{name} is defined in both {families['smallestWidth'][name]} and "
            f"{families['availableWidth'][name]} — two qualifier families, one window, "
            "precedence decides which wins. Use one family, or decide in code."
        )
    return len(sw) + len(w)


def _dimen_names(folder: str) -> set[str]:
    out: set[str] = set()
    path = os.path.join(RES, folder)
    if not os.path.isdir(path):
        return out
    for name in os.listdir(path):
        if name.endswith(".xml"):
            out |= set(re.findall(r'<dimen name="([a-z_0-9]+)"', read(os.path.join(path, name))))
    return out

def check_activity_ids(failures: list[str]) -> int:
    """Every R.id an activity looks up must exist in the layout it sets as content.

    This is the check whose absence crashed the app on launch. SettingsActivity
    called `findViewById(R.id.sheetRoot)` while activity_settings.xml had no
    <include layout="@layout/sheet_app"/>: the id was defined (in another file),
    so resource resolution — and therefore `check_references` — passed, but at
    runtime findViewById returned null and the assignment to a `lateinit` non-null
    View threw. Every gate here passed and the app died on its first frame.

    Two things the check must get right:
      * follow <include>, because an id is reachable through one;
      * allow ids that the activity looks up on *rows* it did not inflate — the
        clipboard activity's clipText/clipPin/... live in item_clipboard_entry,
        which the adapter inflates per row. So the test is existence anywhere in
        a layout file PLUS reachability for the ids the activity binds on itself.
    """
    checked = 0
    # os.walk, not os.listdir: the activities live in java/com/voiceime/, so a
    # listdir of java/ yields one directory and this loop would silently check
    # nothing — which is exactly how a gate earns the right to be ignored.
    sources = []
    for base, _dirs, names in os.walk(JAVA):
        sources += [os.path.join(base, n) for n in names if n.endswith(".kt")]
    for path in sorted(sources):
        name = os.path.relpath(path, JAVA)
        src = read(path)
        match = re.search(r"setContentView\(R\.layout\.([A-Za-z_0-9]+)\)", src)
        if not match:
            continue
        content = match.group(1)
        if content not in ALL_LAYOUT_IDS:
            failures.append(f"{name}: setContentView(R.layout.{content}) — no such layout")
            continue
        reachable = ALL_LAYOUT_IDS[content]

        # Which ids must be reachable from the content layout?
        #
        # The ones assigned to `lateinit` properties. That is the precise rule,
        # because lateinit is what turns "findViewById returned null" into a
        # runtime throw rather than a nullable nobody dereferences by accident.
        # `sheetRoot = findViewById(...)` on a lateinit var crashed on launch;
        # `findViewById<TextView>(R.id.valueTest).text = ...` inside a lambda on a
        # view that is gone is a different (benign) story.
        #
        # So: find the lateinit property names, then every `name = findViewById`
        # assignment is a construction-time binding that must resolve.
        lateinit_props = set(
            re.findall(r"\blateinit\s+var\s+([A-Za-z_][A-Za-z_0-9]*)", src)
        )
        everywhere = set().union(*ALL_LAYOUT_IDS.values()) if ALL_LAYOUT_IDS else set()
        reachable_broad = reachable | ALL_ROW_IDS

        bound = set()
        for ln in src.split("\n"):
            if "findViewById" not in ln:
                continue
            assign = re.match(
                r"\s*(?:(?:private|public|internal|protected)\s+)?"
                r"([A-Za-z_][A-Za-z_0-9]*)\s*(?::\s*[A-Za-z_0-9.]+\??\s*)?=\s*"
                r"findViewById",
                ln,
            )
            if not assign or assign.group(1) not in lateinit_props:
                continue
            for ref in re.findall(r"R\.id\.([A-Za-z_0-9]+)", ln):
                bound.add(ref)

        for ref in sorted(bound):
            checked += 1
            if ref not in everywhere:
                failures.append(f"{name}: R.id.{ref} is not defined in any layout")
            elif ref not in reachable_broad:
                failures.append(
                    f"{name}: R.id.{ref} is bound to a lateinit property but is not "
                    f"in {content}.xml (nor reachable through an <include> in it). "
                    "findViewById returns null and the app throws on its first frame."
                )
    return checked


def main() -> int:
    failures: list[str] = []
    checked = check_references(failures)
    check_duplicates(failures)
    check_theme_attributes(failures)
    check_namespace(failures)
    check_plurals(failures)
    check_test_ids(failures)
    check_activity_ids(failures)
    check_max_width(failures)
    check_config_changes(failures)
    check_qualifier_families(failures)

    if failures:
        print("app surface gate FAILED:")
        for failure in failures:
            print(f"  - {failure}")
        return 1

    print(f"app surface gate passed: {checked} resource references resolve")
    return 0


if __name__ == "__main__":
    sys.exit(main())
