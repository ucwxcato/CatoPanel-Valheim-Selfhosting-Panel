plugins {
    application
    alias(libs.plugins.kotlin.serialization)
}

application { mainClass = "dev.catopanel.daemon.MainKt" }

dependencies {
    implementation(project(":core"))
    implementation(project(":host"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.call.id)
    implementation(libs.ktor.server.call.logging)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.serialization.json)
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)
    implementation(libs.kaml)
    implementation(libs.exposed.core)
    implementation(libs.exposed.jdbc)
    implementation(libs.flyway.core)
    implementation(libs.hikari)
    runtimeOnly(libs.flyway.postgresql)
    runtimeOnly(libs.sqlite)
    runtimeOnly(libs.postgresql)
    runtimeOnly(libs.logback)

    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.json.schema) // Also brings the YAML and JSON readers used in OpenApi.kt
    // A real PostgreSQL without needing Docker on the workstation.
    testImplementation(platform(libs.embedded.postgres.binaries))
    testImplementation(libs.embedded.postgres)
    testImplementation(libs.postgresql) // embedded-postgres asks for an older driver
}

tasks.named<JavaExec>("run") { workingDir = rootDir }

tasks.test {
    val contracts = rootProject.layout.projectDirectory.file("contracts/openapi.yaml")
    inputs.file(contracts)
    systemProperty("catopanel.openapi", contracts.asFile.path)
    inputs.file(rootProject.layout.projectDirectory.file("deploy/config/dev.example.yaml"))
}
