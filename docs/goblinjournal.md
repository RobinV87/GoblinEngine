# GoblinJournal — reusable personal journals (0.4.0-alpha.8)

GoblinJournal is a small shared library, not a database or a sync service. The core artifact exposes JournalRecord<B>, JournalRules<B> and JournalAudit. The Android artifact provides JournalJsonCodec<B>. B is a consumer-owned scope/boundary type; it can represent a reading position, campaign session or another disclosure boundary.

- Stable record UUIDs, permanent entities, descriptions, attributes, notes, observations, theories and directed relationships.
- Structural validation, size limits, endpoint integrity audit and existing v1 revision/tombstone/conflict-copy merge semantics.
- JSON array codec compatible with GoblinReader's alpha.64 records. Consumers supply boundary encoding, decoding and validation and a source/excerpt validator. The engine does not interpret source locators, decide visibility, move scope or authorize reveal.
- Optional versioned JSON envelope (format goblin-journal, version 1, journalId, records); decoding requires the expected journal identity. Existing Reader archives remain raw arrays; no forced migration or new storage key.
- Each consumer owns storage, atomic commits, journal identity, UI, scope enforcement, backup integration and restore preflight. Never merge unrelated journals. Validate the entire encoded/merged result before committing. A missing endpoint is retained for later recovery but should not be displayed as a connection. Records must remain inaccessible when consumer scope forbids disclosure.

## Compatibility and limitations

Historical field names and JSON optional-field behavior are deliberately retained. The timestamp-based merge policy is not a convergent CRDT: equal-time live conflicts preserve a copy, deletion wins ties, and newer revisions win. Conflict-copy UUID derivation depends on the legacy consumer encoder, including platform-dependent JSON field ordering. This release intentionally preserves that behavior; independent audit should address conflict collisions, ordering and hostile input before any migration to canonical identities. The library does not automatically resolve conflicts, delete records or implement entity adoption.

GoblinReader is the first consumer. Its standalone build contains identical fallback source copies; engine-enabled builds use the Maven artifacts. Future apps can adopt the API after acceptance. No existing BookGoblin or SheetGoblin integration is implied.

## Acceptance

Core tests cover opaque scope/source validation, relationship audit and legacy merge. Android JVM codec tests cover raw and versioned round-trips, journal identity, version and size/identity validation. Reader adds an exact alpha.64 encoder regression test and retains its spoiler/restore tests. Publish alpha.8 after Engine CI; run both Reader build modes against the published package. Test a signed upgrade and old backup restoration with disposable copies of existing Codex data before beta. No physical acceptance is claimed by this extraction.
