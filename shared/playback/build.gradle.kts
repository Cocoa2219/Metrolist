plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.wire)
}

wire {
    sourcePath { srcDir("src/commonMain/proto") }
    kotlin {}
}

kotlin {
    jvmToolchain(21)
    compilerOptions.optIn.add("kotlinx.cinterop.ExperimentalForeignApi")

    android {
        namespace = "com.metrolist.shared.playback"
        compileSdk = 37
        minSdk = 26
        withHostTest {}
    }

    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        commonMain.dependencies {
            api(project(":shared:data"))
            api(project(":extraction"))
            api(libs.wire.runtime)
            implementation(libs.ktor.serialization.json)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.websockets)
            implementation(libs.atomicfu)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
    }
}
