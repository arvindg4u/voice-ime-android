.PHONY: help check test build docs contrast surface docs-preview

PY ?= python3

help:
	@echo "Voice IME (NODAL) — one Greg module: :app"
	@echo ""
	@echo "  make check      every gate that runs without an SDK (docs, contrast, surface)."
	@echo "  make docs       docs gate: the decision index is complete and conformant."
	@echo "  make contrast   the app surface's colour tokens clear their WCAG floors."
	@echo "  make surface    every R.* / @type reference resolves, and the two"
	@echo "                  colour namespaces (app_*, ime_*) stay separate."
	@echo "  make docs-preview  serve docs/ on :4173, landing on the concept page."
	@echo "  make test       unit tests (needs JDK 17 + Android SDK platform-35)"
	@echo "  make build      assembleDebug (needs JDK 17 + Android SDK platform-35)"
	@echo ""
	@echo "Read AGENTS.md (how to change the code), docs/decisions/ (why),"
	@echo "docs/LEARNINGS.md (corrections), docs/design/nodal.html (the keyboard),"
	@echo "docs/design/app-surface.html (the settings and clipboard screens)."

# The docs gate is deliberately dependency-free (stdlib Python only), so it runs
# on a machine that has neither JDK 17 nor an Android SDK — which is exactly the
# machine where you most want to know whether a decision was left unindexed.
check: docs contrast surface
	@echo ""
	@echo "Standalone gates OK. Run 'make test' for the unit suite (needs JDK 17 + SDK)."

docs:
	$(PY) tools/check_docs.py

# The three gates above are the ones that can run with neither a JDK nor the
# Android SDK, which is the machine where you most want to know that a colour
# fails its contrast floor or that an R.id is a typo. They belong before the build
# for the same reason the docs gate does: seconds, not a 30-minute APK.
contrast:
	$(PY) tools/check_contrast.py

surface:
	$(PY) tools/check_app_surface.py

# Reading the concept pages matters more than the diff did: they are the
# specification the layouts were built from. docs/ has no index.html, so this
# wraps the server to redirect / at the app-surface page rather than showing a
# directory listing. PORT= to move it.
PORT ?= 4173
docs-preview:
	$(PY) tools/serve_docs.py $(PORT)

# Gradle 8.7 does not run on a JDK newer than 17; fail with the reason rather
# than a cryptic configuration error.
test:
	@test -n "$$ANDROID_HOME" || (echo "ANDROID_HOME is not set — see AGENTS.md 'Toolchain gotcha'"; exit 1)
	./gradlew :app:testDebugUnitTest --stacktrace

build:
	@test -n "$$ANDROID_HOME" || (echo "ANDROID_HOME is not set — see AGENTS.md 'Toolchain gotcha'"; exit 1)
	./gradlew assembleDebug --stacktrace