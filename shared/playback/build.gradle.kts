plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    jvmToolchain(21)
    compilerOptions.optIn.add("kotlinx.cinterop.ExperimentalForeignApi")

    android {
        namespace = "com.metrolist.shared.playback"
        compileSdk = 37
        minSdk = 26
    }

    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api(project(":shared:data"))
            api(project(":extraction"))
        }
    }
}
