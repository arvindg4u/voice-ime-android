// Top-level build file.
// This pair — AGP 8.11.1 with KGP 2.2.21 — is the newest combination JetBrains
// lists as *fully supported* together (kotlinlang.org KGP matrix: 2.2.20–2.2.21
// supports Gradle 7.6.3–8.14 and AGP 7.3.1–8.11.1), and it is the same toolchain
// Material Views 1.14.0 is built with.
//
// Kotlin could not stay at 1.9.24: its matrix tops out at AGP 8.1.0, and AGP 8.9+
// requires Kotlin 2.0.0 or newer. So the Kotlin bump is forced by the AGP bump,
// not a preference — and it brings the K2 compiler with it, which is the part of
// this change with real risk.
//
// AGP 9.x is newer and deliberately not used: it removes the
// `org.jetbrains.kotlin.android` plugin in favour of built-in Kotlin, which
// restructures this file and the module's `kotlinOptions` block while adding no UI
// capability. See ADR 0014.
plugins {
    id("com.android.application") version "8.11.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
}
