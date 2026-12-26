plugins {
    application
    alias(libs.plugins.kotlin.serialization)
}

application {
    mainClass = "dev.catopanel.daemon.MainKt"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED") // SQLite
}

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
    implementation(libs.bouncycastle) // Argon2id, which the JDK does not have
    implementation(libs.logback) // Also compiled against: SafeThrowableConverter
    runtimeOnly(libs.flyway.postgresql)
    runtimeOnly(libs.sqlite)
    runtimeOnly(libs.postgresql)

    testImplementation(project(":testkit"))
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.json.schema) // Also brings the YAML and JSON readers used in OpenApi.kt
    testImplementation(libs.sshd.sftp) // An SFTP client that is not ours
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
    useJUnitPlatform { excludeTags("systemd") }
}

// The real daemon, units, launchers and polkit rule, with a pretend game. Needs root and systemd, and replaces
// what is installed under /usr/lib/catopanel, so it is only for cato-test.
tasks.register<Test>("linuxTest") {
    dependsOn("installDist", ":ctl:installDist")
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    systemProperty("catopanel.repo", rootDir.path)
    systemProperty("catopanel.openapi", rootProject.file("contracts/openapi.yaml").path)
    useJUnitPlatform { includeTags("systemd") }
    outputs.upToDateWhen { false }
}

// A panel with made-up people and servers on a new database, for the browser tests in frontend/e2e.
tasks.register<JavaExec>("e2eServer") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "dev.catopanel.daemon.E2eServerKt"
    systemProperty("catopanel.web", rootProject.file("frontend/dist").path)
    systemProperty("catopanel.fixtures", rootProject.file("contracts/fixtures").path)
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
}
