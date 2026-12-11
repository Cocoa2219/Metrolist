plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    alias(libs.plugins.skie)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)

    android {
        namespace = "com.metrolist.shared.presentation"
        compileSdk = 37
        minSdk = 26
        withHostTest {}
    }

    // The one framework the iOS app links; it re-exports every shared layer.
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
            export(project(":shared:core"))
            export(project(":shared:data"))
            export(project(":shared:playback"))
            export(project(":innertube"))
            export(project(":lyrics"))
            export(project(":extraction"))
        }
    }

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        commonMain.dependencies {
            api(project(":shared:core"))
            api(project(":shared:data"))
            api(project(":shared:playback"))
            api(project(":innertube"))
            api(project(":lyrics"))
            api(project(":extraction"))
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.serialization.json)
        }
        iosMain.dependencies {
            implementation(libs.koin.core)
        }
    }
}
