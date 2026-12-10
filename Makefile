.PHONY: help check test build docs

PY ?= python3

help:
	@echo "Voice IME (NODAL) — one Greg module: :app"
	@echo ""
	@echo "  make check      every gate (docs + unit tests). This is what CI runs."
	@echo "  make docs       docs gate only: the decision index is complete and conformant"
	@echo "  make test       unit tests (needs JDK 17 + Android SDK platform-34)"
	@echo "  make build      assembleDebug (needs JDK 17 + Android SDK platform-34)"
	@echo ""
	@echo "Read AGENTS.md (how to change the code), docs/decisions/ (why),"
	@echo "docs/LEARNINGS.md (corrections), docs/design/nodal.html (the concept)."

# The docs gate is deliberately dependency-free (stdlib Python only), so it runs
# on a machine that has neither JDK 17 nor an Android SDK — which is exactly the
# machine where you most want to know whether a decision was left unindexed.
check: docs
	@echo ""
	@echo "docs OK. Run 'make test' for the unit suite (needs JDK 17 + Android SDK)."

docs:
	$(PY) tools/check_docs.py

# Gradle 8.7 does not run on a JDK newer than 17; fail with the reason rather
# than a cryptic configuration error.
test:
	@test -n "$$ANDROID_HOME" || (echo "ANDROID_HOME is not set — see AGENTS.md 'Toolchain gotcha'"; exit 1)
	./gradlew :app:testDebugUnitTest --stacktrace

build:
	@test -n "$$ANDROID_HOME" || (echo "ANDROID_HOME is not set — see AGENTS.md 'Toolchain gotcha'"; exit 1)
	./gradlew assembleDebug --stacktrace