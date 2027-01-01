plugins {
    `java-library`
    `maven-publish`
    kotlin("jvm") version "2.2.10"
    id("com.android.library") version "8.10.1" apply false
    kotlin("android") version "2.2.10" apply false
}
repositories { mavenCentral() }
group = "com.goblinengine"
version = "0.4.0-alpha.12"
kotlin { jvmToolchain(17) }
dependencies {
    implementation("com.fasterxml.jackson.core:jackson-core:2.18.11")
    testImplementation("junit:junit:4.13.2")
}

publishing {
    publications {
        create<MavenPublication>("core") {
            artifactId = "goblinengine-core"
            from(components["java"])
        }
    }
    repositories {
        maven { name = "bundle"; url = uri(rootProject.layout.buildDirectory.dir("maven-repository")) }
        maven {
            name = "githubPackages"
            url = uri("https://maven.pkg.github.com/robinv87/goblinengine")
            credentials {
                username = providers.environmentVariable("GITHUB_ACTOR").orNull
                password = providers.environmentVariable("GOBLIN_PUBLISH_TOKEN").orNull
            }
        }
    }
}
