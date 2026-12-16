plugins {
    application
    jacoco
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

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

application {
    mainClass = "io.github.ryanputraa.mcpulse.cli.Main"
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("failed") }
    finalizedBy(tasks.jacocoTestReport)
}

tasks.jacocoTestReport {
    reports {
        xml.required = true
        html.required = true
    }
}

tasks.jacocoTestCoverageVerification {
    violationRules {
        rule {
            limit {
                counter = "LINE"
                minimum = "0.85".toBigDecimal()
            }
            limit {
                counter = "BRANCH"
                minimum = "0.80".toBigDecimal()
            }
        }
    }
}

tasks.check { dependsOn(tasks.jacocoTestCoverageVerification) }

tasks.processResources {
    val projectVersion = project.version.toString()
    inputs.property("version", projectVersion)
    filesMatching("**/version.properties") {
        expand("version" to projectVersion)
    }
}

tasks.shadowJar {
    archiveClassifier = ""
    archiveFileName = "mcpulse.jar"
    // Jackson ships as multi-release jars; keep that working and drop module descriptors,
    // which mean nothing in a fat jar on the class path.
    manifest {
        attributes(
            "Implementation-Title" to "mcpulse",
            "Implementation-Version" to project.version,
            "Multi-Release" to "true",
        )
    }
    exclude("module-info.class", "META-INF/versions/*/module-info.class")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// The fat jar is the only artifact; the plain jar and its scripts would ship without the code.
tasks.jar { enabled = false }
listOf("startScripts", "distZip", "distTar").forEach { tasks.named(it) { enabled = false } }
