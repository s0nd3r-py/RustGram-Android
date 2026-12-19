# Security Policy

## Supported Versions

Security fixes and critical stability updates are released on `main` and in the latest **[Releases](https://github.com/s0nd3r-py/RustGram-Android/releases)**.

## Architectural Safeguards

- **Accidental Deletion Protection:** `MessagesController.deleteMessages` includes safeguards preventing unconfirmed background or programmatic message deletion.
- **Application Isolation:** RustGram uses its own `applicationId` (`me.s0nd3r.rustgram`), isolated `ContentProvider` authorities, and v2/v3 APK signing.
- **Edge Backend:** `cloudflare-worker` does not store private chat messages or media files; it relays only ephemeral presence/pet WebSocket events and minimal profile banner metadata.

## Reporting a Vulnerability

If you discover a security vulnerability in the Android client, `rustgram-core`, or `cloudflare-worker`:

1. **Do not** publicly disclose exploit details or unpatched vulnerabilities in public issues.
2. Submit a private vulnerability report via **Security → Advisories** on [`s0nd3r-py/RustGram-Android`](https://github.com/s0nd3r-py/RustGram-Android/security/advisories).
3. Include reproduction steps, affected component/module, and the build version or commit SHA.
