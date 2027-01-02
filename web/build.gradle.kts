plugins {
    id("seriput-common")
    id("application")
}

application {
    mainClass = "io.seriput.web.Main"
}

dependencies {
    implementation(project(":client"))
    implementation(project(":common"))
}
