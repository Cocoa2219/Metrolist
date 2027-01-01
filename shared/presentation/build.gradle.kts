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
            implementation(libs.atomicfu)
            implementation(libs.koin.core)
            // The readings for Japanese, Mandarin and Cantonese, as the phone bundles them.
            implementation(libs.accompanist.lyrics.phonetics.data.japanese)
            implementation(libs.accompanist.lyrics.phonetics.data.mandarin)
            implementation(libs.accompanist.lyrics.phonetics.data.cantonese)
        }
    }
}

// The phonetics data packs ship only inside the Android artifacts; the iOS loader reads them from the
// app bundle, so pregen.sh copies them out: the packs to bundle's root, their notices as a folder.
val phoneticPacks: Configuration by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    for (language in listOf("japanese", "mandarin", "cantonese")) {
        phoneticPacks("com.mocharealm.accompanist:lyrics-phonetics-data-$language-android:${libs.versions.accompanistLyricsPhonetics.get()}@aar")
    }
}

tasks.register<Sync>("syncPhoneticPacks") {
    from(phoneticPacks.map { zipTree(it) }) {
        include("assets/*.lpd", "assets/phonetics-notices/**")
        eachFile { path = path.removePrefix("assets/") }
    }
    includeEmptyDirs = false
    into(rootProject.layout.projectDirectory.dir("iosApp/Phonetics"))
}
