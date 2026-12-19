plugins {
    id("seriput-common")
}

dependencies {
    testImplementation(project(":client"))
    testImplementation("org.testcontainers:testcontainers:${Versions.TESTCONTAINERS}")
    testImplementation("org.testcontainers:junit-jupiter:${Versions.TESTCONTAINERS}")
}
