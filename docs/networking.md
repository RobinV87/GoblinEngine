# Networking milestone v0.3.2

## 1. HTTP transport
NetworkManager performs blocking HTTPS GET requests with exact caller-defined host allowlists, bounded redirects and response size, connect/read timeouts, an optional connectivity callback, and typed outcomes. HTTP status and Retry-After are returned to the caller. Run on an IO worker. The caller owns provider URLs and parsing. No API keys, telemetry or mandatory servers.

Timeouts apply to individual socket operations, not a total request deadline. Platform TLS and DNS are used; the allowlist is not a DNS/IP sandbox. No custom authentication or cookie management. Do not use a process-wide authenticator or cookie handler for sensitive requests without reviewing its behavior. Unit tests cover URL policy and offline rejection; live HTTPS and simulated server response tests remain pending.

## Subsequent milestones
- Request scheduler: per-provider throttling, bounded concurrency and duplicate suppression.
- Retry policy: Retry-After, capped backoff and cancellation.
- Persistent bounded metadata cache: TTL, stale offline reads, eviction.
- Provider chain: app-owned fallback and result semantics.
- Android connectivity and diagnostics adapters.
- BookGoblin pilot integration and device acceptance; then publish 0.3.2.

## 2. Request scheduler
Use one RequestScheduler per app process, with a fixed transport configuration per provider identifier. Calls block on IO workers. Each provider has one active request and a minimum interval measured from completion; global concurrency and distinct pending keys are bounded. Exact provider/URL duplicates share a pending future, not a persistent cache. Successful byte arrays are copied for each caller. Busy and Interrupted are explicit outcomes. No cross-process rate limit, total deadline, bound on duplicate waiting callers, automatic retries or redirect-level scheduling. A waiting caller's interruption does not cancel the owner; owner interruption can fail shared work. Tests cover spacing, capacity and cleanup; dedicated concurrent deduplication and global-limit tests remain pending.

## 3. Retry policy
Default two total GET attempts for IO/timeouts and HTTP 500/502/504. Exponential bounded delay; no retry for permanent errors. HTTP 429/503 returns immediately and records a provider-wide cooldown, parsing Retry-After seconds or RFC1123 date, default 60 seconds, capped at 24 hours. Subsequent requests return synthetic status and remaining delay without contacting provider. Cooldowns are process-local and reset on restart. The global permit is released during retry sleep; the provider lane remains reserved. No jitter, persistent cooldown, total deadline or active socket cancellation yet. Tests cover classification, header parsing, cooldown and retry. Provider fallback remains caller-owned.

## 4. Persistent metadata cache
MetadataCache stores successful response bodies in an app-private disposable directory, keyed by SHA-256 of provider and caller-defined request key. Versioned binary records contain expiry, content type, size and body checksum. Atomic writes; bounded reads; oldest-write eviction by count and bytes. Default 512 entries, 32 MiB total, 2 MiB per body; caller chooses TTL up to 30 days. Explicit allowStale enables expired reads. One owner per directory; no cross-process locking. Only cache public non-sensitive responses after application validation; keys must include locale and all response-varying inputs. No HTTP cache-control interpretation, encryption, stale age limit, automatic scheduler integration or guaranteed eviction on failed disk operations. Cache is disposable and should not be included in user backups. Tests cover restart, expiry, provider separation and bounds; corruption and disk failure tests pending.

## 5. Provider chain
ProviderChain checks fresh cache across ordered providers first, then tries scheduled GETs in order, then optionally returns stale cache if no provider yields a usable result. App decoder distinguishes Found, Empty and Invalid and owns provider-specific parsing. Only Found responses are cached. Result exposes provider, origin and sanitized failure categories/status codes; no raw URLs in attempts. No negative caching, stale age bound, automatic merging of provider results or exception recovery for faulty app decoders. Use only public metadata; cache keys must distinguish all response variants. Tests cover fallback, cache reuse, stale fallback and interruption. Android and real provider integration pending.

## 6. Android adapter
GoblinNetwork wires one app-process scheduler, configured transports, provider chain and disposable cache under cacheDir/goblin-metadata. Manifest declares normal INTERNET and ACCESS_NETWORK_STATE permissions. Connectivity distinguishes offline, unvalidated, validated and unknown; unvalidated/unknown permit an attempted request. Lookup results provide origin and sanitized provider attempts for app UI; no telemetry or persistent diagnostic logs. Default TTL one day. Keep one instance per app process; use IO workers. No background connectivity listener, automatic reconnect queue or active cancellation. Android instrumentation exercises adapter construction and rejected HTTP destination without external network access. Real-device/provider tests pending.

## 7. Pilot release candidate
Version 0.3.2 packages the networking APIs for authenticated distribution. Publish from main after CI passes. BookGoblin integration and physical-device acceptance remain separate gates; this version bump does not certify either. Test repeated searches, offline cache, provider failures, ISBN lookup, locale-specific cache keys and unchanged library data before production adoption.
