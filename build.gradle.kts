plugins {
    application
    id("com.gradleup.shadow") version "8.3.9"
}

group = "io.github.ryanputraa"
version = "0.1.0"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

repositories { mavenCentral() }

dependencies {
    implementation("com.fasterxml.jackson.core:jackson-databind:2.21.4")
    testImplementation(platform("org.junit:junit-bom:5.12.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    mainClass = "io.github.ryanputraa.mcpulse.cli.Main"
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("failed") }
}

tasks.shadowJar {
    archiveClassifier = ""
    archiveFileName = "mcpulse.jar"
}

tasks.jar { enabled = false }
tasks.named("distZip") { dependsOn(tasks.shadowJar) }
