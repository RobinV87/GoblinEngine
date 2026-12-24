# GoblinEngine roadmap

Last updated: 2026-12-03

## Mission

Build a reusable local-first engine for Goblin apps. Users own their data, can export it in documented formats, and can use their apps without accounts, telemetry or mandatory servers.

## Phase 1 — Core foundation (v0.1, complete)

- [x] Kotlin/JVM foundation and Java 17 configuration.
- [x] Bounded reads, SHA-256, safe asset paths and atomic file writes.
- [x] Initial unit tests and architecture documentation authored.
- [x] Merge foundation PR #1 after review.
- [x] Add Gradle wrapper.
- [x] Configure GitHub Actions CI.
- [x] Verify CI build and tests pass ([successful CI run](https://github.com/RobinV87/GoblinEngine/actions/runs/47107294978)).

## Phase 2 — Portable backups (v0.2, JVM implementation verified)

- [x] Document a versioned ZIP format with manifest, app identifier, schema version and checksums.
- [x] Support generic backup payloads including separate assets and notes; consistent SQLite snapshots remain Phase 3.
- [x] Validate archive paths, sizes, checksums and compatibility before restore.
- [x] Stage restores, preserve safety snapshots and support rollback.
- [x] Define explicit replace and app-specific merge policies.
- [x] Test round trips, corrupt archives, simulated interruption and malicious paths (physical power-loss durability not verified).

## Phase 3 — Android persistence (v0.3)

- [x] Verify Android library module build, core dependency and lint in CI.

- [x] Provide Android storage and Storage Access Framework adapters.
- [x] Provide native SQLite migration helpers without imposing a shared domain schema.
- [x] Implement consistent database snapshots, including WAL handling.
- [x] Support app-private assets and user-selected export destinations.
- [ ] Verify emulator instrumentation on API 26 and 36.
- [ ] Complete physical-device and document-provider acceptance tests.

## Phase 4 — BookGoblin pilot (v0.4)

- [ ] Integrate engine incrementally; preserve existing SQLite data and legacy JSON imports.
- [ ] Preserve covers, notes, wishlist, settings and supported activity/history data.
- [ ] Maintain compatibility with existing backup versions.
- [ ] Verify upgrades, export/import and rollback on real devices.

## Phase 5 — Goblin ecosystem (v0.5)

- [ ] Integrate FitGoblin and GearGoblin using app-specific adapters.
- [ ] Extract reusable components only after validating them in multiple apps.
- [ ] Document integration, versioning and compatibility contracts.

## Phase 6 — Shared design system (v0.6)

- [ ] Define shared typography, colors, spacing and accessible components.
- [ ] Keep app-specific identity and domain UI independent.
- [ ] Publish reusable Android UI components and examples.

## Stable release (v1.0)

- [ ] All supported apps pass migration and backup recovery tests.
- [ ] Reproducible builds, documented APIs and stable format specifications.
- [ ] No destructive migration fallback or mandatory cloud dependency.
- [ ] Document limitations and release compatibility policy.

## Scope boundaries

GoblinSync S1–S2 provide encrypted self-hosted snapshots and Android scheduling. S3 app adapters are developed in BookGoblin and GoblinReader. S4A/B adds a provider-neutral archive contract and experimental foreground Google Drive recovery; OAuth setup, consumer upgrades and real-device validation are pending. Scheduled Drive uploads, replication, local folders and WebDAV are separate future milestones. Incremental assets and ecosystem-wide device recovery are future milestones, not release commitments. See [GoblinSync](docs/goblinsync.md). Each app owns its domain schema; the engine owns reusable infrastructure. Never sacrifice recoverability for convenience.

Version labels are proposed milestones, not release dates. Checked foundation items indicate completed setup; build verification is tracked separately. See [foundation PR #1](https://github.com/RobinV87/GoblinEngine/pull/1).

See [Google Drive archive pilot](docs/goblinsync-drive.md) for developer setup and acceptance.
