// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.render

import android.content.Context
import android.content.SharedPreferences

/**
 * Persists OpenGL ES 3.0 shader and display scaling settings in dedicated SharedPreferences
 * so rendering preferences are self-contained and immediately observable by Stream & Settings UI.
 */
class ShaderPreferences(context: Context) {

    companion object {
        private const val PREF_NAME = "chiaki_render_prefs"
        private const val KEY_FORCE_GL = "force_gl_pipeline"
        private const val KEY_SCALE_MODE = "scale_mode"
        private const val KEY_CUSTOM_ZOOM = "custom_zoom"
        private const val KEY_SHADOW_BOOST = "shadow_boost_percent"
        private const val KEY_SHARPEN_MODE = "sharpen_mode"
        private const val KEY_SHARPEN_STRENGTH = "sharpen_strength"
        private const val KEY_DEBAND_ENABLED = "deband_enabled"
        private const val KEY_DEBAND_THRESHOLD = "deband_threshold"
        private const val KEY_DEBAND_ITERATIONS = "deband_iterations"
        private const val KEY_BRIGHTNESS = "brightness"
        private const val KEY_CONTRAST = "contrast"
        private const val KEY_SATURATION = "saturation"
        private const val KEY_GAMMA = "gamma"
        private const val KEY_COLOR_TEMP = "color_temp"
        private const val KEY_HDR_OUTPUT = "hdr_output"
    }

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun load(): ShaderConfig = ShaderConfig(
        forceGlPipeline = prefs.getBoolean(KEY_FORCE_GL, false),
        scaleMode = ScaleMode.fromId(prefs.getString(KEY_SCALE_MODE, ScaleMode.FIT.id)),
        customZoom = prefs.getFloat(KEY_CUSTOM_ZOOM, 1.0f),
        shadowBoostPercent = prefs.getInt(KEY_SHADOW_BOOST, 0),
        sharpeningMode = SharpeningMode.fromId(prefs.getString(KEY_SHARPEN_MODE, SharpeningMode.OFF.id)),
        sharpeningStrength = prefs.getFloat(KEY_SHARPEN_STRENGTH, 0.5f),
        debandingEnabled = prefs.getBoolean(KEY_DEBAND_ENABLED, false),
        debandingThreshold = prefs.getFloat(KEY_DEBAND_THRESHOLD, 0.35f),
        debandingIterations = prefs.getInt(KEY_DEBAND_ITERATIONS, 2),
        brightness = prefs.getFloat(KEY_BRIGHTNESS, 0.0f),
        contrast = prefs.getFloat(KEY_CONTRAST, 1.0f),
        saturation = prefs.getFloat(KEY_SATURATION, 1.0f),
        gamma = prefs.getFloat(KEY_GAMMA, 1.0f),
        colorTemperature = prefs.getFloat(KEY_COLOR_TEMP, 0.0f),
        hdrOutput = prefs.getBoolean(KEY_HDR_OUTPUT, false)
    )

    fun save(config: ShaderConfig) {
        prefs.edit()
            .putBoolean(KEY_FORCE_GL, config.forceGlPipeline)
            .putString(KEY_SCALE_MODE, config.scaleMode.id)
            .putFloat(KEY_CUSTOM_ZOOM, config.customZoom)
            .putInt(KEY_SHADOW_BOOST, config.shadowBoostPercent)
            .putString(KEY_SHARPEN_MODE, config.sharpeningMode.id)
            .putFloat(KEY_SHARPEN_STRENGTH, config.sharpeningStrength)
            .putBoolean(KEY_DEBAND_ENABLED, config.debandingEnabled)
            .putFloat(KEY_DEBAND_THRESHOLD, config.debandingThreshold)
            .putInt(KEY_DEBAND_ITERATIONS, config.debandingIterations)
            .putFloat(KEY_BRIGHTNESS, config.brightness)
            .putFloat(KEY_CONTRAST, config.contrast)
            .putFloat(KEY_SATURATION, config.saturation)
            .putFloat(KEY_GAMMA, config.gamma)
            .putFloat(KEY_COLOR_TEMP, config.colorTemperature)
            .putBoolean(KEY_HDR_OUTPUT, config.hdrOutput)
            .apply()
    }
}
