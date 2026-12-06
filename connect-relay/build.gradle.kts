plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

// Self-hosted relay for Metrolist Connect. Forwards end-to-end encrypted blobs between devices
// that share a room id; it never sees accounts or playback. Run with ./gradlew :connect-relay:run
// or build the Docker image (see Dockerfile).
kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("com.metrolist.relay.RelayKt")
}

dependencies {
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.websockets)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.junit)
}
