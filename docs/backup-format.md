# Goblin backup format v1

A standard ZIP archive containing manifest.json (UTF-8 JSON) and one or more files under data/. The manifest has formatVersion (1), appId, schemaVersion (positive integer), createdAt (UTC ISO-8601), and entries (array of path, size in bytes, sha256 lowercase hex). Paths are relative to the ZIP root and begin with data/. No directory entries are required. Paths are ASCII letters, digits, dots, underscores and hyphens separated by slashes; empty, dot and dot-dot segments are forbidden. Paths are unique ignoring ASCII case and cannot be ancestors of other file paths. The manifest is written last. Readers must not rely on entry order.

Example:
```json
{"formatVersion":1,"appId":"com.example.books","schemaVersion":1,"createdAt":"2026-12-03T00:00:00Z","entries":[{"path":"data/notes/example.md","size":0,"sha256":"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"}]}
```

Apps choose their own payload layout (e.g. data/library.sqlite, data/covers/, data/notes/, data/settings.json). Database files must be consistent snapshots prepared by the app, never a copy of a live WAL database. The exporter streams bytes and hashes the exact bytes written. Inputs must be stable, trusted app-private files. Default limits: 10,000 files, 256 MiB per file, 2 GiB total uncompressed payload, 4 MiB manifest. Limits are configurable by callers. Export writes a sibling temporary file and atomically publishes it; existing destinations are rejected by default. Callers must serialize writes to the same destination and use a trusted directory. Atomic publication does not guarantee directory metadata durability after power loss.

Checksums detect corruption, not authenticity. Archives are not encrypted. Validation, safe extraction, restore, merge, Android SAF and legacy backup readers are later milestones. Do not import an archive merely because it was created by this exporter.
