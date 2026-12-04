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
