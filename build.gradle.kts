buildscript {
    // The Android plugin has to sit next to the Kotlin one; without it the core still builds on any computer.
    if (System.getenv("URC_CORE_ONLY") == null) {
        repositories { google(); mavenCentral() }
        dependencies { classpath("com.android.tools.build:gradle:8.13.0") }
    }
}

plugins {
    kotlin("multiplatform") version "2.2.21" apply false
    kotlin("android") version "2.2.21" apply false
    kotlin("plugin.compose") version "2.2.21" apply false
    kotlin("plugin.serialization") version "2.2.21" apply false
}
