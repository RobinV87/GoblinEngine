plugins {
    id("com.android.library")
    `maven-publish`
    kotlin("android")
}
repositories {
    google()
    mavenCentral()
}
group = "com.goblinengine"
version = rootProject.version
android {
    namespace = "com.goblinengine.android"
    compileSdk = 36
    publishing { singleVariant("release") { withSourcesJar() } }
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }
dependencies {
    api(project(":"))
    implementation("androidx.work:work-runtime:2.10.1")
    implementation("com.hierynomus:smbj:0.15.0")
    // Patched transitive provider version; keep the dependency visible to downstream apps.
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.android.gms:play-services-auth:21.6.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:core:1.6.1")
}

publishing {
    publications {
        create<MavenPublication>("release") {
            artifactId = "goblinengine-android"
            afterEvaluate { from(components["release"]) }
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
