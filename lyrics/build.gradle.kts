plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    alias(libs.plugins.kotlin.serialization)
}

// Lyrics providers, parsing and romanization shared by the phone, watch and iOS apps. The code keeps its original
// packages (com.metrolist.music.lyrics, com.metrolist.kugou, ...) so the phone app's imports didn't change.
kotlin {
    jvmToolchain(21)

    android {
        namespace = "com.metrolist.lyrics"
        compileSdk = 37
        minSdk = 26

        withHostTest {
            isIncludeAndroidResources = true
        }
    }

    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api(project(":innertube"))
            api(project(":shared:core"))
            api(libs.accompanist.lyrics.core)
            // Only the engine: each app adds the language data packs it ships and hands them to LyricsPhonetics.
            api(libs.accompanist.lyrics.phonetics.runtime)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.client.encoding)
            implementation(libs.ktor.serialization.json)
            implementation(libs.atomicfu)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
            implementation(libs.robolectric)
            implementation(libs.androidx.test.core)
            implementation(libs.accompanist.lyrics.phonetics.data.japanese)
        }
    }
}

// Robolectric's FileDescriptor interceptor goes through jdk.internal.access.SharedSecrets, which the JDK
// doesn't export to unnamed modules.
tasks.withType<Test>().configureEach {
    jvmArgs(
        "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
        "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
        "--add-opens=java.base/java.io=ALL-UNNAMED",
    )
}
