# GoblinGuard — supply-chain security baseline

The independent GoblinGuard Security workflow runs on PRs, pushes to main, Monday mornings and manual dispatch. It uses read-only repository permissions, no release/signing secrets, pinned action commits, and scanner binaries verified against SHA-256 digests recorded from upstream GitHub release assets. No application versions, publishing workflows or signing keys change.

## Coverage and evidence

- Dependabot configuration requests weekly Gradle, Python and GitHub Actions updates. Review changes and run normal tests; do not auto-merge dependency updates.
- The CI-only Gradle task resolves the JVM runtime and Android release runtime component graphs, including transitive Maven dependencies. It fails if resolution is incomplete.
- A clean Python virtual environment resolves GoblinSync requirements. The CycloneDX component inventory combines both environments; OSV-Scanner checks resolved versions against public vulnerability intelligence. The report and SBOM are retained as Actions artifacts for 30 days.
- Gitleaks scans history reachable from the checked-out commit and the working tree. Findings are redacted; raw secret artifacts are not uploaded. Rotate confirmed exposed credentials immediately; deleting a commit or suppressing a rule does not revoke a credential.

## Triage and limitations

A red security job may mean a real finding, a false positive, a dependency resolution problem or an unavailable service. Investigate the actual logs; do not disable scanners to obtain green CI. No blanket ignore rules. Any accepted exception needs a reason, owner, expiry and tracked issue.

This is an inventory of resolved runtime package versions, not an attestation of the exact shipped artifact. It does not cover every build plugin, runner tool, OS package, container base image, binary asset, unreachable/deleted Git ref or application logic bug. Python ranges are resolved at scan time, so future work should lock production dependencies and verify artifacts. No claim is made that the repository is free of vulnerabilities or secrets.

The security workflow currently fails on findings or scan errors independently of the existing build and release workflows. Required branch checks and publication gating are not changed. Enable Dependabot alerts and secret scanning in repository settings where available. Review initial findings before making these checks mandatory. Add static analysis, dependency verification, release provenance and app-level scans next.

## First scan remediation

The initial scan resolved 67 components and reported advisories affecting bcprov-jdk18on 1.75, jackson-core 2.18.6 and cryptography 47.0.0. Upgrade the provider to 1.85, Jackson to 2.18.11 and cryptography to 50.0.2, based on the reported fixed ranges. Re-run the complete security scan and ordinary build, Android instrumentation and signed Samba tests. This is not a reachability assessment. Existing published engine artifacts and standalone app dependencies still need a new release and adoption. No advisories are suppressed.
