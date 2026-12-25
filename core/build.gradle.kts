// Pure logic only: no Ktor, database, file or process access.
plugins { alias(libs.plugins.kotlin.serialization) }

dependencies { implementation(libs.serialization.json) }

tasks.test {
    val fixtures = rootProject.layout.projectDirectory.dir("contracts/fixtures/launch")
    inputs.dir(fixtures)
    systemProperty("catopanel.launchFixtures", fixtures.asFile.path)
    // Rewrites the expected files: ./gradlew :core:test -PupdateGoldens. Review the diff before committing.
    systemProperty("catopanel.updateGoldens", providers.gradleProperty("updateGoldens").isPresent)
}
