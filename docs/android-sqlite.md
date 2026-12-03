# SQLite ownership and transactions

GoblinDatabase wraps Android SQLiteOpenHelper. Each app supplies DatabaseSchema.create and upgrade, with its own tables and version. Foreign keys are enabled in onConfigure and WAL is enabled by default. Downgrades fail rather than deleting data. No Room dependency or common domain schema is imposed.

Use one owner per database, on a background thread. Operations are serialized per owner; no cross-process or cross-owner locking is promised. Read callbacks receive a normal SQLiteDatabase, not an enforced read-only connection; do not write from them. Callbacks must not retain database handles, cursors, or spawn asynchronous work. Transactions propagate exceptions and roll back; nested writes are rejected. Do not manually manage transactions inside callbacks. Close after all users stop. Integrity checks can be expensive and do not check foreign key violations; app-level validation remains necessary.

Existing BookGoblin databases must not be opened with a guessed schema or version. Integration will use the actual schema and migration paths. Consistent WAL snapshots, migration orchestration, SAF and device tests are later phases. JVM tests only validate options; Android SQLite behavior requires instrumentation.
