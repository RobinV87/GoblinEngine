plugins { kotlin("jvm") version "2.2.10" }
repositories { mavenCentral() }
group = "com.goblinengine"
version = "0.1.0-SNAPSHOT"
kotlin { jvmToolchain(17) }
dependencies { testImplementation("junit:junit:4.13.2") }
