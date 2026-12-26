plugins { application }

application {
    applicationName = "ctl"
    mainClass = "dev.catopanel.ctl.MainKt"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED") // SQLite
}

dependencies {
    implementation(project(":daemon"))
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)
}
