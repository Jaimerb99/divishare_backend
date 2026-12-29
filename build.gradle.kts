plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(ktorLibs.plugins.ktor)
    alias(libs.plugins.kotlin.serialization)
}

group = "com.jrb"
version = "1.0.0-SNAPSHOT"

application {
    mainClass = "io.ktor.server.netty.EngineMain"
}

kotlin {
    jvmToolchain(21)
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
    implementation(libs.exposed.java.time)
    implementation(libs.hikaricp)
    implementation(libs.postgresql)
    implementation(libs.jbcrypt)
    implementation(libs.javax.mail)

    // Logs
    implementation(libs.logback.classic)

    testImplementation(kotlin("test"))
    testImplementation(ktorLibs.server.testHost)
    testImplementation(ktorLibs.client.websockets)
    testImplementation(libs.bundles.testing)

    // Cloudinary
    implementation(libs.cloudinary)

}

tasks.test {
    useJUnitPlatform()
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
}

tasks.test {
    // Tests never call Cloudinary, but the SDK needs a cloud name to build URLs
    environment("CLOUDINARY_CLOUD_NAME", dotenv["CLOUDINARY_CLOUD_NAME"] ?: "test-cloud")
    environment(dotenv.filterKeys { it != "CLOUDINARY_CLOUD_NAME" })
}