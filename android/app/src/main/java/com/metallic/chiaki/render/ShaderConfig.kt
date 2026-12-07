// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.render

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class ScaleMode(val id: String) {
    FIT("fit"),
    ZOOM_TO_FILL("zoom_to_fill"),
    STRETCH("stretch");

    companion object {
        fun fromId(id: String?): ScaleMode =
            entries.firstOrNull { it.id == id } ?: FIT
    }
}

enum class SharpeningMode(val id: String) {
    OFF("off"),
    CAS("cas"),
    RCAS("rcas"),
    FSR("fsr");

    companion object {
        fun fromId(id: String?): SharpeningMode =
            entries.firstOrNull { it.id == id } ?: OFF
    }
}

/**
 * Configuration for the OpenGL ES 3.0 video post-processing pipeline.
 * When [needsGlPipeline] is false, [VideoSurfaceHost] keeps the zero-copy
 * [android.view.SurfaceView] path directly connected to MediaCodec.
 */
data class ShaderConfig(
    val forceGlPipeline: Boolean = false,
    val scaleMode: ScaleMode = ScaleMode.FIT,
    val customZoom: Float = 1.0f,
    val shadowBoostPercent: Int = 0,
    val sharpeningMode: SharpeningMode = SharpeningMode.OFF,
    val sharpeningStrength: Float = 0.5f,
    val debandingEnabled: Boolean = false,
    val debandingThreshold: Float = 0.35f,
    val debandingIterations: Int = 2,
    val brightness: Float = 0.0f,
    val contrast: Float = 1.0f,
    val saturation: Float = 1.0f,
    val gamma: Float = 1.0f,
    val colorTemperature: Float = 0.0f,
    val hdrOutput: Boolean = false
) {
    fun needsGlPipeline(): Boolean {
        if (forceGlPipeline) return true
        if (abs(customZoom - 1.0f) > 0.001f) return true
        if (shadowBoostPercent > 0) return true
        if (sharpeningMode != SharpeningMode.OFF && sharpeningStrength > 0.001f) return true
        if (debandingEnabled) return true
        if (abs(brightness) > 0.001f) return true
        if (abs(contrast - 1.0f) > 0.001f) return true
        if (abs(saturation - 1.0f) > 0.001f) return true
        if (abs(gamma - 1.0f) > 0.001f) return true
        if (abs(colorTemperature) > 0.001f) return true
        return false
    }

    fun hasActiveColorAdjust(): Boolean {
        if (abs(brightness) > 0.001f) return true
        if (abs(contrast - 1.0f) > 0.001f) return true
        if (abs(saturation - 1.0f) > 0.001f) return true
        if (abs(gamma - 1.0f) > 0.001f) return true
        if (abs(colorTemperature) > 0.001f) return true
        return false
    }

    /**
     * Computes `chiaki_shadow_curve` (floor, 1/span, gain) matching `gui/src/shadowboost.cpp`.
     * Uses display black and 5%-of-reference-white shadow range delinearized into output transfer.
     */
    fun computeShadowCurve(): FloatArray {
        val out = FloatArray(3)
        computeShadowCurveInto(out)
        return out
    }

    fun computeShadowCurveInto(out: FloatArray) {
        val percent = shadowBoostPercent.coerceIn(0, 100)
        if (percent <= 0) {
            out[0] = 0f
            out[1] = 0f
            out[2] = 0f
            return
        }

        val minLuma = 0.0f
        val maxLuma = 1.0f
        val shadowLimit = min(minLuma + 0.05f, maxLuma)

        val black = delinearize(minLuma, hdrOutput)
        val limit = delinearize(shadowLimit, hdrOutput)
        val floor = max(black, 0.0f)
        val span = limit - floor
        if (span <= 1e-6f) {
            out[0] = 0f
            out[1] = 0f
            out[2] = 0f
            return
        }

        out[0] = floor
        out[1] = 1.0f / span
        out[2] = 1.5f * percent / 100.0f
    }

    companion object {
        private fun delinearize(linear: Float, pq: Boolean): Float {
            val v = linear.coerceIn(0f, 1f)
            return if (pq) {
                // SMPTE ST 2084 (PQ) OETF approximation for HDR10 nominal range
                val m1 = 0.1593017578125
                val m2 = 78.84375
                val c1 = 0.8359375
                val c2 = 18.8515625
                val c3 = 18.6875
                val ym1 = (v * 0.01).pow(m1)
                ((c1 + c2 * ym1) / (1.0 + c3 * ym1)).pow(m2).toFloat()
            } else {
                // Standard sRGB OETF
                if (v <= 0.0031308f) {
                    12.92f * v
                } else {
                    (1.055 * v.toDouble().pow(1.0 / 2.4) - 0.055).toFloat()
                }
            }
        }
    }
}
