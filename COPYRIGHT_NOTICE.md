# Copyright Notice — DroidDeb App

**Product Name:** DroidDeb App  
**Copyright Owner:** Muhammad Slamet Ridho Novianto  
**Copyright Year:** 2026  
**Notice:** `Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.`

---

## 1. Official Ownership & Authorship

DroidDeb App—including its Android application source code (`app/`), native C container launcher (`native/launcher.c`), shell orchestration and bootstrap scripts (`native/scripts/`), embedded web control interface, UI design tokens, documentation, and release artifacts—is the exclusive intellectual property of **Muhammad Slamet Ridho Novianto (2026)**.

## 2. Usage Restrictions

Unless explicitly granted in writing by **Muhammad Slamet Ridho Novianto**, no person or entity may:

1. Claim authorship, ownership, or original creation of DroidDeb App or any substantial portion thereof.
2. Remove, obscure, alter, or falsify copyright headers, license files, in-app attribution, or web control attribution.
3. Redistribute, re-upload, repackage, mirror, or publish modified or unmodified builds (`.apk`, binaries, or source archives).
4. Use DroidDeb App, its source code, or derived builds for commercial purposes, paid distribution, bundled OEM offerings, or SaaS monetization.
5. Abuse or repurpose DroidDeb App for unauthorized access, malware delivery, or unlawful network activity.

Full legal terms are specified in [LICENSE](./LICENSE).

## 3. Release Signing, Integrity Verification & Realistic Anti-Tamper Disclosure

DroidDeb App includes:
- **APK Release Signing (`v2` / `v3`)** configured via a private release keystore (`keystore.properties`, excluded from version control).
- **Runtime Integrity Inspection (`IntegrityChecker`)**, which reads the installed APK's signing certificate SHA-256 digest, computes the SHA-256 hash of the installed APK file and deployed scripts, and compares the runtime signing digest against the expected release fingerprint embedded at build time.

### Honest Technical Boundary (Client-Side Anti-Tamper)

No client-side check running on a user-controlled Android device—especially a rooted device—can provide absolute, unbreakable anti-tamper protection:
- An attacker with full control of the device or APK decompilation tools (`apktool`, `jadx`, Frida, Magisk/LSPosed) can patch bytecode, replace hardcoded fingerprint constants, or hook `PackageManager` APIs.
- Therefore, `IntegrityChecker` is designed as a **transparent tamper-evident & build-authenticity diagnostic** (helping legitimate users verify official builds and detect accidental corruption or casual repackaging), **not** as a claim of invincible DRM.
- Stronger enforcement, if ever required in future distributions, must combine official signed release channels with server-side attestation (such as Play Integrity API) and legal enforcement of copyright.

---

**Contact & Permissions:** Any request for licensing, redistribution, or commercial permission must be obtained in writing from **Muhammad Slamet Ridho Novianto**.
