# Android runtime gate

Engine CI runs JVM tests, Android build/lint, and separate connected instrumentation jobs on API 26 and 36 Google APIs x86_64 emulators. Both emulator jobs must pass before declaring the Android persistence milestone verified. Reports are uploaded per API. Existing snapshot and migration tests run alongside new foreign-key, transaction rollback, failed upgrade/safety backup and thumbnail tests.

Manual acceptance still required: physical Android device, native picker cancellation, local/SD/document providers, persisted grant revocation, provider write failure, full disk, app process death and real BookGoblin upgrade/restore. Emulator tests are not proof of power-loss durability or all provider behavior. No release or production app migration is authorized by this test gate alone.
