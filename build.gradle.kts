plugins {
    `java-library`
    kotlin("jvm") version "2.2.10"
    id("com.android.library") version "8.10.1" apply false
    kotlin("android") version "2.2.10" apply false
}
repositories { mavenCentral() }
group = "com.goblinengine"
version = "0.3.0-SNAPSHOT"
kotlin { jvmToolchain(17) }
dependencies {
    implementation("com.fasterxml.jackson.core:jackson-core:2.18.6")
    testImplementation("junit:junit:4.13.2")
}
