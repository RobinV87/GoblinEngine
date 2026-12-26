# GoblinCodex cache contract (alpha.9)

The core provides CodexCacheKey and CodexBridge. Exact EPUB SHA-256, analysis version, last complete readable element and analysis mode form a deterministic cache identity. Never substitute a full-book graph for a prefix graph; inferred aliases and classifications could leak later knowledge. Empty/unresolved scope is not persisted. User overrides and journals are not part of derived graph storage.

Consumers own their databases (Android sandbox isolation). GoblinReader is the canonical EPUB cache owner. Retain up to three recent prefix graphs per edition; update compatible caches without rescanning, and rebuild on changed scope or algorithm. Bridge data must be scoped, bounded and approved; never export the raw EPUB or the raw graph. No cross-device cache export is included in alpha.9.

Release: merge Engine, run Publish private engine packages on main (alpha.9), verify both Maven artifacts, then merge the Reader and BookGoblin consumer changes. Standalone consumers may vendor the identical contract. No separate engine APK is required.
