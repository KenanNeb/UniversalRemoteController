plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("org.jetbrains.compose") version "1.9.3"
}

// The iPhone app. It is a plain program that tools/iphone.sh puts into a folder with Info.plist, so no Xcode project is needed.
kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { t ->
        t.binaries.executable {
            baseName = "UniversalPult"
            entryPoint = "urc.ios.main"
            if (t.name == "iosSimulatorArm64") linkerOpts("-sectcreate", "__TEXT", "__entitlements", file("simulator.entitlements").path)
        }
    }
    sourceSets {
        iosMain {
            // The screens are shared with the Android app.
            kotlin.srcDir("../ui/src")
            dependencies {
                implementation(project(":core"))
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material3)
                implementation(compose.ui)
                implementation(compose.materialIconsExtended)
            }
        }
    }
}
