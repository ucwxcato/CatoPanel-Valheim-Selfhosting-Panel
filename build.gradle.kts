import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    base
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

val catalog = libs

subprojects {
    // Windows allows 8191 characters in a line, and the list of all libraries is longer.
    tasks.withType<CreateStartScripts>().configureEach {
        doLast { windowsScript.writeText(windowsScript.readText().replace(Regex("(?m)^set CLASSPATH=.*$"), Regex.escapeReplacement("set CLASSPATH=%APP_HOME%\\lib\\*"))) }
    }
    apply(plugin = "org.jetbrains.kotlin.jvm")

    group = "dev.catopanel"
    version = providers.gradleProperty("panelVersion").getOrElse("0.1.4")

    dependencyLocking { lockAllConfigurations() }

    extensions.configure<KotlinJvmProjectExtension> {
        jvmToolchain(25)
        compilerOptions {
            // The host runs Java 21, so also limit the JDK API to 21.
            jvmTarget = JvmTarget.JVM_21
            freeCompilerArgs.add("-Xjdk-release=21")
            allWarningsAsErrors = true
        }
    }
    tasks.withType<Jar>().configureEach { manifest { attributes("Implementation-Version" to project.version) } }
    tasks.withType<JavaCompile>().configureEach { options.release = 21 }

    dependencies {
        "testImplementation"(platform(catalog.junit.bom))
        "testImplementation"(catalog.junit.jupiter)
        "testRuntimeOnly"(catalog.junit.launcher)
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        testLogging { events("failed", "skipped") }
    }

    // Refreshes every lockfile: ./gradlew resolveAll --write-locks
    tasks.register("resolveAll") {
        doLast { configurations.filter { it.isCanBeResolved }.forEach { it.resolve() } }
    }
}

// A transitive dependency must never pull a pinned library below the catalog version.
val checkPins = tasks.register("checkPins") {
    group = "verification"
    val pins = rootProject.extensions.getByType<VersionCatalogsExtension>().named("libs").let { libs ->
        libs.libraryAliases.map { libs.findLibrary(it).get().get() }
            .filter { !it.version.isNullOrEmpty() }
            .associate { it.module.toString() to it.version!! }
    }
    val locks = subprojects.map { it.file("gradle.lockfile") }
    inputs.files(locks)
    doLast {
        fun parts(v: String) = v.split('.', '-').map { it.toIntOrNull() ?: 0 }
        fun below(a: String, b: String): Boolean {
            val (x, y) = parts(a) to parts(b)
            for (i in 0 until maxOf(x.size, y.size)) {
                val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
                if (d != 0) return d < 0
            }
            return false
        }
        val bad = locks.flatMap { file ->
            check(file.exists()) { "Missing ${file.path}. Run ./gradlew resolveAll --write-locks" }
            file.readLines().filter { ':' in it && !it.startsWith("#") }.mapNotNull { line ->
                val (group, name, version) = line.substringBefore('=').split(':')
                val floor = pins["$group:$name"] ?: pins["io.ktor:ktor-server-core"].takeIf { group == "io.ktor" }
                if (floor != null && below(version, floor)) "${file.parentFile.name}: $group:$name $version is below $floor" else null
            }
        }
        check(bad.isEmpty()) { bad.joinToString("\n") }
    }
}
tasks.named("check") { dependsOn(checkPins) }

// What people install: build/release/catopanel-<version>.tar.gz. Build the frontend first.
tasks.register<Tar>("release") {
    group = "distribution"
    val version = project(":daemon").version.toString()
    archiveFileName = "catopanel-$version.tar.gz"
    destinationDirectory = layout.buildDirectory.dir("release")
    compression = Compression.GZIP
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    val web = layout.projectDirectory.dir("frontend/dist")
    doFirst { check(web.file("index.html").asFile.exists()) { "Build the frontend first: npm --prefix frontend ci && npm --prefix frontend run build" } }

    val versionFile = resources.text.fromString("$version\n")
    // The same on Windows, where files have no such permissions.
    dirPermissions { unix("755") }
    filePermissions { unix("644") }
    into("catopanel-$version") {
        from(versionFile) { rename { "VERSION" } }
        for (program in listOf("daemon", "ctl")) from(project(":$program").tasks.named("installDist")) {
            into(program)
            exclude("**/*.bat")
            eachFile { if (relativePath.parent?.lastName == "bin") permissions { unix("755") } }
        }
        from(web) { into("web") }
        from("deploy/systemd") { into("systemd") }
        from("deploy/polkit") { into("polkit") }
        from("deploy/proxy") { into("proxy") }
        from("deploy/bin") { include("cato-launch", "cato-steamcmd", "catopanel"); filePermissions { unix("755") } }
        from("deploy") { include("install.sh", "uninstall.sh"); filePermissions { unix("755") } }
        from("DOCS/GUIDE.md", "SECURITY.md")
    }
}
