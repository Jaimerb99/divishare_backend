plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(ktorLibs.plugins.ktor)
    alias(libs.plugins.kotlin.serialization)
}

group = "com.jrb"
version = "1.0.0-SNAPSHOT"

// Java 24 and later warn when a library loads native code, and Netty does
val nativeAccess = "--enable-native-access=ALL-UNNAMED"

application {
    mainClass = "io.ktor.server.netty.EngineMain"
    applicationDefaultJvmArgs = listOf(nativeAccess)
}

kotlin {
    // Gradle downloads it by itself if it is not installed (foojay plugin in settings.gradle.kts)
    jvmToolchain(25)
}

dependencies {
    implementation(ktorLibs.serialization.kotlinx.json)
    implementation(ktorLibs.server.auth)
    implementation(ktorLibs.server.auth.jwt)
    implementation(ktorLibs.server.config.yaml)
    implementation(ktorLibs.server.contentNegotiation)
    implementation(ktorLibs.server.core)
    implementation(ktorLibs.server.cors)
    implementation(ktorLibs.server.netty)
    implementation(ktorLibs.server.websockets)
    implementation(libs.ktor.server.status.pages)

    implementation(libs.exposed.core)
    implementation(libs.exposed.jdbc)
    implementation(libs.hikaricp)
    implementation(libs.postgresql)
    implementation(libs.bcrypt)
    implementation(libs.angus.mail)

    // Logs
    implementation(libs.logback.classic)

    testImplementation(kotlin("test"))
    testImplementation(ktorLibs.server.testHost)
    testImplementation(ktorLibs.client.websockets)
    testImplementation(libs.bundles.testing)

    // Cloudinary
    implementation(libs.cloudinary)
    // The HTTP client that it brings, without the holes of the version it asks for
    constraints {
        implementation(libs.hc.client)
        implementation(libs.hc.core)
        implementation(libs.hc.http2)
    }

}

tasks.test {
    useJUnitPlatform()
    jvmArgs(nativeAccess)
}

// Load variables from .env (if present) so they are available in run and test
val dotenv: Map<String, String> = file(".env").takeIf { it.exists() }
    ?.readLines()
    ?.map { it.trim() }
    ?.filter { it.isNotEmpty() && !it.startsWith("#") && "=" in it }
    ?.associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }
    ?: emptyMap()

tasks.withType<JavaExec>().configureEach {
    environment(dotenv)
    jvmArgs(nativeAccess)
}

tasks.test {
    // Tests never call Cloudinary, but the SDK needs a cloud name to build URLs
    environment("CLOUDINARY_CLOUD_NAME", dotenv["CLOUDINARY_CLOUD_NAME"] ?: "test-cloud")
    environment(dotenv.filterKeys { it != "CLOUDINARY_CLOUD_NAME" })
}