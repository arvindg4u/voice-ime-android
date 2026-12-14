plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.voiceime"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.voiceime"
        minSdk = 26
        targetSdk = 34
        // versionCode is what Android compares when installing, and it is a
        // LIFETIME maximum, not a per-branch counter. This repo has parallel
        // branches that each bumped it independently, so a release cut from one
        // branch can easily be lower than a build someone already has — and then
        // the install fails as a downgrade, with no clue why.
        //
        //   19 -> 22   branches `expo-redesign` and `fix/settings-sheet-crash-v2`
        //              are at 21 and their APKs were published as drafts.
        //
        // Before raising this, check every branch:
        //   for b in $(git ls-remote --heads origin | sed 's#.*refs/heads/##'); do
        //     gh api "repos/{owner}/{repo}/contents/app/build.gradle.kts?ref=$b" \
        //       --jq .content | base64 -d | grep versionCode
        //   done
        versionCode = 22
        versionName = "1.9.0"
    }

    signingConfigs {
        create("release") {
            // CI provides these via VOICEIME_* secrets; local builds without
            // them fall back to the debug keystore (assembleRelease unsigned
            // locally is not supported — use CI artifacts).
            val ksFile = System.getenv("VOICEIME_KEYSTORE_FILE")
            if (!ksFile.isNullOrEmpty()) {
                storeFile = file(ksFile)
                storePassword = System.getenv("VOICEIME_STORE_PASSWORD")
                keyAlias = System.getenv("VOICEIME_KEY_ALIAS")
                keyPassword = System.getenv("VOICEIME_KEY_PASSWORD")
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

// JVM target lives here, not in `android { kotlinOptions { } }`: that block has been
// deprecated since Kotlin 2.0.0 and Kotlin 2.2.0 raised the deprecation to an error.
// The old spelling would fail this build outright, not warn.
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // DEPRECATED UPSTREAM, DELIBERATELY FROZEN. EncryptedSharedPreferences,
    // EncryptedFile and MasterKey were all deprecated in security-crypto 1.1.0
    // (stable 2025-07); Google ships no drop-in replacement and no migration
    // guide, splitting the artifact into Security-State /
    // Security-App-Authenticator / Security-Identity-Credential and steering new
    // work to direct Tink + Android Keystore use. It still works and carries
    // real security weight here (SettingsStore holds the API keys;
    // EncryptedFileHistoryCrypto seals clipboard history), so treat this pin as
    // load-bearing: do not bump, trim, or "modernise" it piecemeal. Any change
    // needs its own migration decision and a crypto test pass.
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    // Direct pin of the exact tink-android version security-crypto:1.1.0-alpha06
    // already resolves (runtime scope there, so not on our compile classpath).
    // Needed to compile the fenced JVM-test fallback in HistoryCrypto.kt.
    implementation("com.google.crypto.tink:tink-android:1.8.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.robolectric:robolectric:4.12.1")
    testImplementation("androidx.test:core:1.6.1")
}
