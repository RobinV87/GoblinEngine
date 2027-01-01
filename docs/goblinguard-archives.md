# GoblinGuard phase 3 — hostile ZIP inputs

ArchiveGuard is a reusable read-only preflight for ZIP-based EPUB and CBZ imports. Existing engine backup validation already checks its strict manifest, hashes, paths and inflated-byte ceilings; it remains unchanged.

## Usage and trust boundary

Stage the incoming file in an app-private directory with a bounded copy before opening it. Keep the staged bytes immutable through validation and subsequent parsing. Call ArchiveGuard.inspect(path, limits) off the UI thread, reject exceptions and remove the staged copy on failure. Select explicit per-format limits for compressed bytes, inflated total, individual entry bytes, count, path length and depth. The defaults are conservative starting points, not compatibility guarantees for every comic or backup.

The guard compares central and local ZIP entries, checks actual streamed bytes and CRC, rejects duplicate/case/Unicode-colliding names, traversal, ambiguous separators and file/directory conflicts. It does not extract files. Never trust a ZIP entry as an output path; use a private extraction root, reject links and use create-only bounded writes if extraction is needed.

This is not a malware scanner or parser sandbox. It does not certify XML/HTML, images, nested archives, RAR/CBR, JSON, encrypted entries or EPUB semantics. ZIP metadata checks do not replace bounded reads in the consuming parser, image pixel limits, disabled external XML entities/DTD, restricted WebView behavior and cancellation/time budgets. Do not extract nested archives automatically. Do not expose raw parser errors or full untrusted filenames in logs.

Next: publish a new engine version after green CI and integrate preflight at the actual import boundaries in GoblinReader and Comic Engine, with ordinary large-book regression tests. Audit RAR, XML and JSON separately. Existing apps and backups are unchanged by this PR alone.
