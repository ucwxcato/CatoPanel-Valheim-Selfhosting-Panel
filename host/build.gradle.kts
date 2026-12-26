plugins { alias(libs.plugins.kotlin.serialization) }

dependencies {
    implementation(project(":core"))
    implementation(libs.serialization.json)
    implementation(libs.compress) // java.util.zip hides which entries are symlinks
    testImplementation(project(":testkit"))
}

tasks.test {
    val fixtures = rootProject.layout.projectDirectory.dir("contracts/fixtures")
    inputs.dir(fixtures)
    systemProperty("catopanel.fixtures", fixtures.asFile.path)
}
