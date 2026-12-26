plugins { `java-library` }

dependencies {
    api(project(":core"))
    api(project(":host"))
    implementation(libs.compress)
}

tasks.test {
    val fixtures = rootProject.layout.projectDirectory.dir("contracts/fixtures")
    inputs.dir(fixtures)
    systemProperty("catopanel.fixtures", fixtures.asFile.path)
}
