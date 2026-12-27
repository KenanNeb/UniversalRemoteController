import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

kotlin {
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes"); optIn.add("kotlin.uuid.ExperimentalUuidApi") }
    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    // The iPhone half is built on a Mac only.
    if (org.gradle.internal.os.OperatingSystem.current().isMacOsX) { iosArm64(); iosSimulatorArm64() }
    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        commonTest.dependencies { implementation(kotlin("test")) }
        jvmTest.dependencies {
            implementation(kotlin("test-junit5"))
            implementation("com.squareup.okhttp3:mockwebserver:4.12.0")
        }
    }
}

tasks.withType<JavaCompile>().configureEach { sourceCompatibility = "17"; targetCompatibility = "17" }
tasks.named<Test>("jvmTest") {
    useJUnitPlatform()
    // The infrared database is built into the app's assets; tests read the very same file.
    systemProperty("irdb", rootProject.file("app/src/main/assets/irdb").path)
    testLogging { showStandardStreams = System.getenv("REAL_ADB") != null || System.getenv("REAL_TV") != null; events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
