# GoblinEngine

Local-first Kotlin libraries for the Goblin ecosystem. No mandatory account, telemetry or server.

## Foundation (0.1.0 development)
The JVM core provides bounded stream reads, SHA-256 integrity, safe relative asset paths and atomic local file writes. Android adapters and app-specific Room databases are subsequent milestones. Each app owns its schema and sandbox; the engine does not create a shared cross-app database.

Reference: [BookGoblin](https://github.com/RobinV87/BookGoblin). Its current SQLiteOpenHelper stores JSON payloads and verifies legacy imports transactionally. Preserve existing IDs, legacy backups and rollback paths when integrating. Do not copy its book-specific models into the engine.

Build with JDK 17 and Gradle 8.12.1: `gradle test`. No wrapper yet.

## Roadmap
1. Core file and integrity primitives with tests.
2. Versioned ZIP backup manifest, streaming validation, staged restore and explicit merge/replace policies.
3. Android SAF adapter, app-specific Room migrations and asset storage.
4. BookGoblin adapter with migration fixtures and device tests before release.
5. FitGoblin and GearGoblin adapters; optional shared Compose design system.

Portable exports should use documented standard formats (JSON metadata, SQLite snapshots where appropriate, Markdown and separate assets). No proprietary encryption or automatic destructive migration. Backups may contain sensitive data; never upload them by default.

## GoblinSync (experimental)

Optional encrypted snapshot synchronisation and self-hosted recovery. See [deployment and protocol](docs/goblinsync.md). No app integration or automatic sync is enabled by adding this module.
