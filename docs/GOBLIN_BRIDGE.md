# GoblinBridge v1 foundation

Both apps retain their own storage. Work and edition IDs are assigned by BookGoblin or explicit user linking; SHA-256 identifies the exact EPUB. No automatic fuzzy matching in v1.

The Android adapter checks installed package certificate SHA-256 pins before constructing a package-targeted open-book intent. Integrators must declare package visibility queries and obtain pins independently from signed release APKs. Never trust a certificate simply because an app is installed. No keys or passwords are shared.

The reader receiver must validate protocol version and file ID, resolve only existing private library entries, and reject unknown IDs. An open-book intent is navigation only, not permission to read files or mutate collection data. No exported progress provider exists yet. Future sensitive exchange must verify caller UID and certificate, enforce bounded payloads, and deduplicate event IDs transactionally.

Reading progress is a fraction plus an edition-specific optional locator; never silently convert it into physical page counts. Timestamp alone is not sufficient for conflict resolution. No automatic completion, history mutation or cross-device sync in this phase.

Acceptance: core validation tests, Android adapter compilation, then separate app PRs for receiver, trusted discovery, explicit linking and device tests. Existing signing keys remain unchanged. No release version bump until foundation CI is verified.
