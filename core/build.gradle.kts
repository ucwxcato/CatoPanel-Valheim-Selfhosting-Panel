// Pure logic only: no Ktor, database, file or process access.
plugins { alias(libs.plugins.kotlin.serialization) }

dependencies {
    implementation(libs.serialization.json)
    testImplementation(project(":testkit"))
}

tasks.test {
    val fixtures = rootProject.layout.projectDirectory.dir("contracts/fixtures")
    inputs.dir(fixtures)
    systemProperty("catopanel.fixtures", fixtures.asFile.path)
    systemProperty("catopanel.launchFixtures", fixtures.dir("launch").asFile.path)
    // Rewrites the expected files: ./gradlew :core:test -PupdateGoldens. Review the diff before committing.
    systemProperty("catopanel.updateGoldens", providers.gradleProperty("updateGoldens").isPresent)
}
