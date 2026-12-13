/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

object CopyrightInfo {
    const val PRODUCT_NAME = "DroidDeb App"
    const val OWNER_NAME = "Muhammad Slamet Ridho Novianto"
    const val YEAR = "2026"
    const val NOTICE_LINE = "Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved."
    const val LICENSE_NAME = "DroidDeb Proprietary & Source-Available License"

    val POLICY_BULLETS = listOf(
        "Exclusive copyright and authorship belong to Muhammad Slamet Ridho Novianto (2026).",
        "Claiming ownership, rebranding, or removing attribution from source code, APK, UI, or Web Control is strictly prohibited.",
        "Redistribution, mirroring, repackaging, or commercial use without prior written permission is prohibited.",
        "Personal, non-commercial, educational, and private device administration use is permitted under LICENSE terms."
    )

    const val ANTI_TAMPER_DISCLOSURE =
        "IntegrityChecker inspects the APK signing certificate SHA-256 and file digests to detect " +
            "accidental corruption or casual repackaging. On user-controlled or rooted Android devices, " +
            "no client-side check is unbreakable (tools like apktool or Frida can patch/hook checks); " +
            "therefore this mechanism serves as transparent build verification rather than absolute DRM."
}
