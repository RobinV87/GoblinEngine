# Boundaries and migration policy

BookGoblin currently stores ordered JSON records in SQLite, exports version 1–2 JSON backups with embedded covers, and uses app-private cover files. Keep those readers in BookGoblin until migration is verified.

Engine owns generic I/O, integrity and eventually backup transport. Apps own domain models, database schemas, validation and conflict decisions. Do not share a live database between Android packages. Use Storage Access Framework for user-selected export locations.

Future backup format: ZIP with manifest.json, schema version, app identifier, relative paths, sizes and SHA-256 digests; separate assets and Markdown. Validate limits and paths before staging; checksums detect corruption, not malicious authorship. Restore only after preview and a verified safety snapshot. No automatic overwrite. Database snapshots must be transactionally consistent, including WAL handling.

Room migration: preserve IDs and ordering, map JSON fields to typed entities, validate counts and semantic equality, retain legacy data until verified. Test old fixtures and failure rollback. Never use destructive migration fallback.

Current atomic file primitive requires an existing parent and atomic-move support. It syncs file contents but does not guarantee directory metadata durability after power loss. Android SAF requires a separate adapter.
