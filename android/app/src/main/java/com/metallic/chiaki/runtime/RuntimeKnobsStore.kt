// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.runtime

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import com.metallic.chiaki.lib.ChiakiRuntimeNative
import com.metallic.chiaki.render.ShaderPreferences

data class RuntimeKnobs(
    val lowLatencyMode: String = "vendor",       // "vendor" | "standard" | "off"
    val reorderTimeoutUs: Int = 2000,            // 0..16000
    val fecEarlyFlush: Boolean = true,
    val audioBackend: String = "libopus",        // "libopus" | "mediacodec"
    val audioPrefillFrames: Int = 2,             // 1..4
    val oboeSharingMode: String = "shared",      // "exclusive" | "shared"
    val backgroundMode: String = "pip",          // "pip" | "keepalive_60s" | "disconnect"
    val forceGlPipeline: Boolean = false,
    val recvmmsgEnabled: Boolean = true,
    val refreshRatePolicy: String = "low_latency_120hz"
) {
    fun lowLatencyModeInt(): Int = when (lowLatencyMode) {
        "off" -> 0
        "standard" -> 1
        else -> 2
    }

    fun audioBackendInt(): Int = if (audioBackend == "mediacodec") 1 else 0

    fun oboeSharingModeInt(): Int = if (oboeSharingMode == "shared") 1 else 0

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "low_latency_mode" to lowLatencyMode,
        "reorder_timeout_us" to reorderTimeoutUs,
        "fec_early_flush" to fecEarlyFlush,
        "audio_backend" to audioBackend,
        "audio_prefill_frames" to audioPrefillFrames,
        "oboe_sharing_mode" to oboeSharingMode,
        "background_mode" to backgroundMode,
        "force_gl_pipeline" to forceGlPipeline,
        "recvmmsg_enabled" to recvmmsgEnabled,
        "refresh_rate_policy" to refreshRatePolicy
    )
}

class RuntimeKnobsStore(private val context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val defaultPrefs: SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)

    fun load(): RuntimeKnobs {
        val rawBackgroundMode = if (prefs.contains(KEY_BACKGROUND_MODE)) {
            prefs.getString(KEY_BACKGROUND_MODE, "pip")
        } else {
            defaultPrefs.getString("background_mode", "pip")
        }
        val forceGlPipeline = if (prefs.contains(KEY_FORCE_GL_PIPELINE)) {
            prefs.getBoolean(KEY_FORCE_GL_PIPELINE, false)
        } else {
            ShaderPreferences(context).load().forceGlPipeline
        }
        return RuntimeKnobs(
            lowLatencyMode = normalizeLowLatencyMode(prefs.getString(KEY_LOW_LATENCY_MODE, "vendor")),
            reorderTimeoutUs = prefs.getInt(KEY_REORDER_TIMEOUT_US, 2000).coerceIn(0, 16000),
            fecEarlyFlush = prefs.getBoolean(KEY_FEC_EARLY_FLUSH, true),
            audioBackend = normalizeAudioBackend(prefs.getString(KEY_AUDIO_BACKEND, "libopus")),
            audioPrefillFrames = prefs.getInt(KEY_AUDIO_PREFILL_FRAMES, 2).coerceIn(1, 4),
            oboeSharingMode = normalizeOboeSharingMode(prefs.getString(KEY_OBOE_SHARING_MODE, "shared")),
            backgroundMode = normalizeBackgroundMode(rawBackgroundMode),
            forceGlPipeline = forceGlPipeline,
            recvmmsgEnabled = prefs.getBoolean(KEY_RECVMMSG_ENABLED, true),
            refreshRatePolicy = normalizeRefreshRatePolicy(prefs.getString(KEY_REFRESH_RATE_POLICY, "low_latency_120hz"))
        )
    }

    fun save(knobs: RuntimeKnobs) {
        val normalizedBackgroundMode = normalizeBackgroundMode(knobs.backgroundMode)
        prefs.edit()
            .putString(KEY_LOW_LATENCY_MODE, normalizeLowLatencyMode(knobs.lowLatencyMode))
            .putInt(KEY_REORDER_TIMEOUT_US, knobs.reorderTimeoutUs.coerceIn(0, 16000))
            .putBoolean(KEY_FEC_EARLY_FLUSH, knobs.fecEarlyFlush)
            .putString(KEY_AUDIO_BACKEND, normalizeAudioBackend(knobs.audioBackend))
            .putInt(KEY_AUDIO_PREFILL_FRAMES, knobs.audioPrefillFrames.coerceIn(1, 4))
            .putString(KEY_OBOE_SHARING_MODE, normalizeOboeSharingMode(knobs.oboeSharingMode))
            .putString(KEY_BACKGROUND_MODE, normalizedBackgroundMode)
            .putBoolean(KEY_FORCE_GL_PIPELINE, knobs.forceGlPipeline)
            .putBoolean(KEY_RECVMMSG_ENABLED, knobs.recvmmsgEnabled)
            .putString(KEY_REFRESH_RATE_POLICY, normalizeRefreshRatePolicy(knobs.refreshRatePolicy))
            .apply()
        if (defaultPrefs.getString("background_mode", null) != normalizedBackgroundMode) {
            defaultPrefs.edit().putString("background_mode", normalizedBackgroundMode).apply()
        }
        val sp = ShaderPreferences(context)
        val currentShader = sp.load()
        if (currentShader.forceGlPipeline != knobs.forceGlPipeline) {
            sp.save(currentShader.copy(forceGlPipeline = knobs.forceGlPipeline))
        }
    }

    internal fun syncBackgroundModeFromPreferences(mode: String) {
        val normalized = normalizeBackgroundMode(mode)
        if (prefs.getString(KEY_BACKGROUND_MODE, null) != normalized) {
            prefs.edit().putString(KEY_BACKGROUND_MODE, normalized).apply()
        }
    }

    fun applyToNative(knobs: RuntimeKnobs = load()) {
        runCatching {
            ChiakiRuntimeNative.setRuntimeKnobs(
                reorderTimeoutUs = knobs.reorderTimeoutUs.coerceIn(0, 16000),
                fecEarlyFlush = knobs.fecEarlyFlush,
                audioPrefillFrames = knobs.audioPrefillFrames.coerceIn(1, 4),
                lowLatencyMode = knobs.lowLatencyModeInt(),
                audioBackend = knobs.audioBackendInt(),
                oboeSharingMode = knobs.oboeSharingModeInt(),
                recvmmsgEnabled = knobs.recvmmsgEnabled
            )
        }
    }

    fun setKnob(key: String, rawValue: String): Result<RuntimeKnobs> {
        val current = load()
        val updated = applyKnobUpdate(current, key, rawValue).getOrElse { return Result.failure(it) }
        save(updated)
        applyToNative(updated)
        return Result.success(updated)
    }

    fun applyBatch(updates: Map<String, Any?>): Result<RuntimeKnobs> {
        val current = load()
        val updated = applyBatchUpdates(current, updates).getOrElse { return Result.failure(it) }
        save(updated)
        applyToNative(updated)
        return Result.success(updated)
    }

    companion object {
        private const val PREFS_NAME = "chiaki_runtime_knobs"
        private const val KEY_LOW_LATENCY_MODE = "low_latency_mode"
        private const val KEY_REORDER_TIMEOUT_US = "reorder_timeout_us"
        private const val KEY_FEC_EARLY_FLUSH = "fec_early_flush"
        private const val KEY_AUDIO_BACKEND = "audio_backend"
        private const val KEY_AUDIO_PREFILL_FRAMES = "audio_prefill_frames"
        private const val KEY_OBOE_SHARING_MODE = "oboe_sharing_mode"
        private const val KEY_BACKGROUND_MODE = "background_mode"
        private const val KEY_FORCE_GL_PIPELINE = "force_gl_pipeline"
        private const val KEY_RECVMMSG_ENABLED = "recvmmsg_enabled"
        private const val KEY_REFRESH_RATE_POLICY = "refresh_rate_policy"

        fun normalizeLowLatencyMode(v: String?): String = when (v?.lowercase()?.trim()) {
            "off", "0", "disabled" -> "off"
            "standard", "1", "std" -> "standard"
            else -> "vendor"
        }

        fun normalizeAudioBackend(v: String?): String = when (v?.lowercase()?.trim()) {
            "mediacodec", "1" -> "mediacodec"
            else -> "libopus"
        }

        fun normalizeOboeSharingMode(v: String?): String = when (v?.lowercase()?.trim()) {
            "exclusive", "0" -> "exclusive"
            else -> "shared"
        }

        fun normalizeBackgroundMode(v: String?): String = when (v?.lowercase()?.trim()) {
            "keepalive_60s", "keepalive", "60s" -> "keepalive_60s"
            "disconnect", "off" -> "disconnect"
            else -> "pip"
        }

        fun normalizeRefreshRatePolicy(v: String?): String = when (v?.lowercase()?.trim()) {
            "adaptive_throttle", "adaptive", "throttle", "0" -> "adaptive_throttle"
            "balanced", "smart", "1" -> "balanced"
            "low_latency_120hz", "low_latency", "120hz", "locked_120hz", "2" -> "low_latency_120hz"
            else -> "low_latency_120hz"
        }

        fun applyKnobUpdate(current: RuntimeKnobs, key: String, rawValue: String): Result<RuntimeKnobs> {
            val v = rawValue.trim()
            return when (key.trim()) {
                "low_latency_mode", "low_latency_Grouping" ->
                    Result.success(current.copy(lowLatencyMode = normalizeLowLatencyMode(v)))
                "reorder_timeout_us" -> {
                    val parsed = v.toIntOrNull()
                        ?: return Result.failure(IllegalArgumentException("Invalid reorder_timeout_us: $v"))
                    Result.success(current.copy(reorderTimeoutUs = parsed.coerceIn(0, 16000)))
                }
                "fec_early_flush" ->
                    Result.success(current.copy(fecEarlyFlush = parseBool(v)))
                "audio_backend" ->
                    Result.success(current.copy(audioBackend = normalizeAudioBackend(v)))
                "audio_prefill_frames" -> {
                    val parsed = v.toIntOrNull()
                        ?: return Result.failure(IllegalArgumentException("Invalid audio_prefill_frames: $v"))
                    Result.success(current.copy(audioPrefillFrames = parsed.coerceIn(1, 4)))
                }
                "oboe_sharing_mode" ->
                    Result.success(current.copy(oboeSharingMode = normalizeOboeSharingMode(v)))
                "background_mode" ->
                    Result.success(current.copy(backgroundMode = normalizeBackgroundMode(v)))
                "force_gl_pipeline" ->
                    Result.success(current.copy(forceGlPipeline = parseBool(v)))
                "recvmmsg_enabled" ->
                    Result.success(current.copy(recvmmsgEnabled = parseBool(v)))
                "refresh_rate_policy" ->
                    Result.success(current.copy(refreshRatePolicy = normalizeRefreshRatePolicy(v)))
                else -> Result.failure(IllegalArgumentException("Unknown knob: $key"))
            }
        }

        fun applyBatchUpdates(current: RuntimeKnobs, updates: Map<String, Any?>): Result<RuntimeKnobs> {
            if (updates.isEmpty()) {
                return Result.failure(IllegalArgumentException("No runtime knobs provided"))
            }
            var working = current
            for ((key, value) in updates) {
                if (value == null) {
                    return Result.failure(IllegalArgumentException("Null value for knob: $key"))
                }
                working = applyKnobUpdateStrict(working, key, value.toString())
                    .getOrElse { return Result.failure(it) }
            }
            return Result.success(working)
        }

        fun applyKnobUpdateStrict(current: RuntimeKnobs, key: String, rawValue: String): Result<RuntimeKnobs> {
            val v = rawValue.trim()
            val normalizedKey = key.trim()
            val valid = when (normalizedKey) {
                "low_latency_mode", "low_latency_Grouping" -> v.lowercase() in setOf("off", "0", "disabled", "standard", "1", "std", "vendor", "2", "auto")
                "audio_backend" -> v.lowercase() in setOf("libopus", "0", "mediacodec", "1")
                "oboe_sharing_mode" -> v.lowercase() in setOf("shared", "1", "exclusive", "0")
                "background_mode" -> v.lowercase() in setOf("pip", "keepalive_60s", "keepalive", "60s", "disconnect", "off")
                "refresh_rate_policy" -> v.lowercase() in setOf(
                    "adaptive_throttle", "adaptive", "throttle", "0",
                    "balanced", "smart", "1",
                    "low_latency_120hz", "low_latency", "120hz", "locked_120hz", "2"
                )
                "fec_early_flush", "force_gl_pipeline", "recvmmsg_enabled" -> parseBoolStrict(v) != null
                "reorder_timeout_us", "audio_prefill_frames" -> true
                else -> false
            }
            if (!valid) {
                return Result.failure(IllegalArgumentException("Invalid value '$rawValue' for knob '$key'"))
            }
            return applyKnobUpdate(current, normalizedKey, v)
        }

        private fun parseBoolStrict(v: String): Boolean? = when (v.lowercase()) {
            "true", "1", "on" -> true
            "false", "0", "off" -> false
            else -> null
        }

        private fun parseBool(v: String): Boolean =
            v.equals("true", ignoreCase = true) || v == "1" || v.equals("on", ignoreCase = true)
    }
}
