/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

enum class AiFitTier(val label: String) {
    RECOMMENDED("Recommended"),
    SUPPORTED("Fits"),
    TOO_HEAVY("Too Heavy")
}

data class LocalAiModel(
    val id: String,
    val name: String,
    val params: String,
    val category: String,
    val sizeMb: Int,
    val minRamMb: Int,
    val recommendedRamMb: Int,
    val filename: String,
    val downloadUrl: String,
    val summary: String
)

data class EvaluatedAiModel(
    val model: LocalAiModel,
    val tier: AiFitTier,
    val reason: String
)

data class AiChatMessage(
    val isUser: Boolean,
    val text: String
)

/**
 * Curated catalog of open-weights GGUF models runnable locally on Android phones (CPU-only via llama.cpp)
 * across Unisoc, MediaTek, Snapdragon, Exynos, and x86/x86_64 — from 2 GB RAM / 8 GB storage devices up to flagships.
 */
object LocalAiCatalog {

    const val AI_SERVER_PORT = 8081

    val MODELS: List<LocalAiModel> = listOf(
        LocalAiModel(
            id = "smollm2-360m",
            name = "SmolLM2 360M Instruct",
            params = "0.36B · Q4_K_M",
            category = "Ultra-Light",
            sizeMb = 271,
            minRamMb = 1400,
            recommendedRamMb = 2000,
            filename = "smollm2-360m-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/HuggingFaceTB/SmolLM2-360M-Instruct-GGUF/resolve/main/smollm2-360m-instruct-q4_k_m.gguf",
            summary = "Tercepat & terkecil — cocok untuk HP 2 GB RAM / 8 GB storage (Android 7–15)."
        ),
        LocalAiModel(
            id = "qwen2.5-0.5b",
            name = "Qwen2.5 0.5B Instruct",
            params = "0.5B · Q4_K_M",
            category = "Ultra-Light",
            sizeMb = 400,
            minRamMb = 1800,
            recommendedRamMb = 2800,
            filename = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
            summary = "Asisten cepat berbahasa Indonesia & Inggris, hemat RAM & muat di HP 8 GB storage."
        ),
        LocalAiModel(
            id = "tinyllama-1.1b",
            name = "TinyLlama 1.1B Chat",
            params = "1.1B · Q4_K_M",
            category = "Lightweight",
            sizeMb = 669,
            minRamMb = 2400,
            recommendedRamMb = 3500,
            filename = "tinyllama-1.1b-chat-v1.0.Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/TheBloke/TinyLlama-1.1B-Chat-v1.0-GGUF/resolve/main/tinyllama-1.1b-chat-v1.0.Q4_K_M.gguf",
            summary = "Model chat 1.1B ringan untuk HP RAM 3 GB+."
        ),
        LocalAiModel(
            id = "llama-3.2-1b",
            name = "Llama 3.2 1B Instruct",
            params = "1.2B · Q4_K_M",
            category = "Balanced",
            sizeMb = 808,
            minRamMb = 2800,
            recommendedRamMb = 3800,
            filename = "Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            summary = "Kualitas bahasa & ringkasan sangat baik untuk HP RAM 3–4 GB."
        ),
        LocalAiModel(
            id = "qwen2.5-coder-1.5b",
            name = "Qwen2.5 Coder 1.5B",
            params = "1.5B · Q4_K_M",
            category = "Coding",
            sizeMb = 1120,
            minRamMb = 3200,
            recommendedRamMb = 4000,
            filename = "qwen2.5-coder-1.5b-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf",
            summary = "Model coding lokal (Python, Bash, JS, Kotlin) — cocok dipakai OpenCode CLI offline."
        ),
        LocalAiModel(
            id = "qwen2.5-1.5b",
            name = "Qwen2.5 1.5B Instruct",
            params = "1.5B · Q4_K_M",
            category = "Balanced",
            sizeMb = 1120,
            minRamMb = 3200,
            recommendedRamMb = 4000,
            filename = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            summary = "Asisten umum multifungsi untuk HP RAM 4 GB+ (Indonesia & Inggris lancar)."
        ),
        LocalAiModel(
            id = "llama-3.2-3b",
            name = "Llama 3.2 3B Instruct",
            params = "3.2B · Q4_K_M",
            category = "Performance",
            sizeMb = 2020,
            minRamMb = 5200,
            recommendedRamMb = 6500,
            filename = "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            summary = "Penalaran tinggi untuk HP RAM 6–8 GB+ dengan storage lega."
        ),
        LocalAiModel(
            id = "qwen2.5-coder-3b",
            name = "Qwen2.5 Coder 3B",
            params = "3.1B · Q4_K_M",
            category = "Coding Pro",
            sizeMb = 2100,
            minRamMb = 5500,
            recommendedRamMb = 7000,
            filename = "qwen2.5-coder-3b-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-Coder-3B-Instruct-GGUF/resolve/main/qwen2.5-coder-3b-instruct-q4_k_m.gguf",
            summary = "Model coding offline kelas menengah untuk HP RAM 6–8 GB+."
        )
    )

    fun findById(id: String): LocalAiModel? = MODELS.firstOrNull { it.id == id }

    fun evaluateForDevice(
        memoryTotalMb: Long,
        freeStorageGb: Float,
        primaryAbi: String
    ): List<EvaluatedAiModel> {
        val freeMb = (freeStorageGb * 1024f).toInt()
        val is32Bit = primaryAbi.equals("armeabi-v7a", ignoreCase = true) || primaryAbi.equals("x86", ignoreCase = true)

        return MODELS.map { m ->
            val needStorageMb = m.sizeMb + 350 // leave breathing headroom for OS/container
            when {
                is32Bit && m.sizeMb > 900 -> EvaluatedAiModel(
                    model = m,
                    tier = AiFitTier.TOO_HEAVY,
                    reason = "CPU 32-bit ($primaryAbi) maksimal nyaman <= 1B model"
                )
                freeMb < needStorageMb -> EvaluatedAiModel(
                    model = m,
                    tier = AiFitTier.TOO_HEAVY,
                    reason = "Butuh ~${needStorageMb} MB kosong (tersisa ${freeMb} MB)"
                )
                memoryTotalMb < m.minRamMb -> EvaluatedAiModel(
                    model = m,
                    tier = AiFitTier.TOO_HEAVY,
                    reason = "Butuh minimal ${(m.minRamMb / 1000f)} GB RAM (HP ini ${String.format("%.1f", memoryTotalMb / 1024f)} GB)"
                )
                memoryTotalMb >= m.recommendedRamMb -> EvaluatedAiModel(
                    model = m,
                    tier = AiFitTier.RECOMMENDED,
                    reason = "Ideal untuk RAM ${String.format("%.1f", memoryTotalMb / 1024f)} GB & sisa ${String.format("%.1f", freeStorageGb)} GB"
                )
                else -> EvaluatedAiModel(
                    model = m,
                    tier = AiFitTier.SUPPORTED,
                    reason = "Bisa jalan di HP ini (tutup app berat saat inference)"
                )
            }
        }
    }

    fun hardwareSummary(memoryTotalMb: Long, freeStorageGb: Float, primaryAbi: String, cores: Int): String {
        val ramGb = memoryTotalMb / 1024f
        val tier = when {
            ramGb < 2.5f || freeStorageGb < 1.5f -> "Ultra-Light (0.36B–0.5B GGUF)"
            ramGb < 3.6f -> "Lightweight (0.5B–1.1B GGUF)"
            ramGb < 5.5f -> "Balanced / Coding 1.5B (Qwen2.5 1.5B / Llama 3.2 1B)"
            else -> "Performance (hingga 3B GGUF)"
        }
        return String.format(
            "%.1f GB RAM · %.1f GB free · %d cores (%s) → %s",
            ramGb,
            freeStorageGb,
            cores,
            primaryAbi.ifBlank { "arm64" },
            tier
        )
    }
}
