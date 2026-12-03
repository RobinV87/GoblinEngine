# Android library architecture

The existing root project remains the platform-independent JVM core. The :android module is an Android library (AAR) exposing the core through an api project dependency. This avoids relocating the tested core. Android minimum SDK 26 matches the BookGoblin baseline; compile SDK 36, Java 17, AGP 8.10.1 and existing Gradle 8.12.1 are selected for the initial build. No app permissions or cloud services are introduced.

GoblinDirectories provides app-private asset storage and disposable staging. Staging is cache storage, not a durable recovery location. Restore journals and recovery snapshots must stay in persistent storage. The library does not yet provide SQLite, SAF, migrations, publication, or device-tested startup recovery. An AAR alone does not bundle its JVM dependencies; a future published Maven artifact must include dependency metadata. CI builds the AAR, runs JVM tests and Android lint; emulator/device tests are future work.
