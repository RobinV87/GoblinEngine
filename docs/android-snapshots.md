# SQLite snapshots

Call GoblinDatabase.snapshot with a canonical app-private staging directory, on a background thread. The owner serializes operations, checks the WAL checkpoint, closes its helper, copies the main file with a byte limit, normalizes the copy to DELETE journal mode, checks schema version and integrity, and rejects leftover sidecars. Subsequent owner operations reopen the live database lazily. The source is not converted to DELETE mode.

Use the returned Closeable snapshot with BackupExporter.export and snapshot.backupSource(). Keep it open until export completes. The app must coordinate assets and settings separately for a consistent whole-app backup. This requires a single database owner and no external connections, processes or leaked handles. It does not provide online backups while writers continue. Integrity check is not a foreign-key check. Cache staging may be evicted; retry on failure. No physical power-loss guarantee.

Runtime tests require Android instrumentation; CI compilation and JVM tests alone cannot establish SQLite behavior.
