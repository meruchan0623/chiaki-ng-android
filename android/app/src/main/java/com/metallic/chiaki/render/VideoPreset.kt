// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.render

import com.squareup.moshi.JsonClass
import kotlin.math.abs

@JsonClass(generateAdapter = true)
data class VideoStreamParams(
    val resolution: String,
    val fps: Int,
    val codec: String,
    val bitrateKbps: Int,
    val refreshRatePolicy: String
)

@JsonClass(generateAdapter = true)
data class VideoPreset(
    val id: String,
    val name: String,
    val subtitle: String = "",
    val isBuiltIn: Boolean = false,
    val updatedAtMs: Long = 0L,
    val forceGlPipeline: Boolean = false,
    val scaleModeId: String = ScaleMode.FIT.id,
    val customZoom: Float = 1.0f,
    val shadowBoostPercent: Int = 0,
    val sharpeningModeId: String = SharpeningMode.OFF.id,
    val sharpeningStrength: Float = 0.5f,
    val debandingEnabled: Boolean = false,
    val debandingThreshold: Float = 0.35f,
    val debandingIterations: Int = 2,
    val brightness: Float = 0.0f,
    val contrast: Float = 1.0f,
    val saturation: Float = 1.0f,
    val gamma: Float = 1.0f,
    val colorTemperature: Float = 0.0f,
    val hdrOutput: Boolean = false,
    val streamParams: VideoStreamParams? = null
) {
    fun toShaderConfig(): ShaderConfig = ShaderConfig(
        forceGlPipeline = forceGlPipeline,
        scaleMode = ScaleMode.fromId(scaleModeId),
        customZoom = customZoom,
        shadowBoostPercent = shadowBoostPercent,
        sharpeningMode = SharpeningMode.fromId(sharpeningModeId),
        sharpeningStrength = sharpeningStrength,
        debandingEnabled = debandingEnabled,
        debandingThreshold = debandingThreshold,
        debandingIterations = debandingIterations,
        brightness = brightness,
        contrast = contrast,
        saturation = saturation,
        gamma = gamma,
        colorTemperature = colorTemperature,
        hdrOutput = hdrOutput
    )

    val usesGlPipeline: Boolean
        get() = toShaderConfig().needsGlPipeline()

    fun matchesShaderConfig(
        config: ShaderConfig,
        ignoreHdrOutput: Boolean = (streamParams == null)
    ): Boolean {
        if (forceGlPipeline != config.forceGlPipeline) return false
        if (ScaleMode.fromId(scaleModeId) != config.scaleMode) return false
        if (abs(customZoom - config.customZoom) > FLOAT_EPSILON) return false
        if (shadowBoostPercent != config.shadowBoostPercent) return false
        if (SharpeningMode.fromId(sharpeningModeId) != config.sharpeningMode) return false
        if (abs(sharpeningStrength - config.sharpeningStrength) > FLOAT_EPSILON) return false
        if (debandingEnabled != config.debandingEnabled) return false
        if (abs(debandingThreshold - config.debandingThreshold) > FLOAT_EPSILON) return false
        if (debandingIterations != config.debandingIterations) return false
        if (abs(brightness - config.brightness) > FLOAT_EPSILON) return false
        if (abs(contrast - config.contrast) > FLOAT_EPSILON) return false
        if (abs(saturation - config.saturation) > FLOAT_EPSILON) return false
        if (abs(gamma - config.gamma) > FLOAT_EPSILON) return false
        if (abs(colorTemperature - config.colorTemperature) > FLOAT_EPSILON) return false
        if (!ignoreHdrOutput && hdrOutput != config.hdrOutput) return false
        return true
    }

    fun withShaderConfig(
        config: ShaderConfig,
        updatedAtMs: Long,
        streamParams: VideoStreamParams? = this.streamParams
    ): VideoPreset = copy(
        updatedAtMs = updatedAtMs,
        forceGlPipeline = config.forceGlPipeline,
        scaleModeId = config.scaleMode.id,
        customZoom = config.customZoom,
        shadowBoostPercent = config.shadowBoostPercent,
        sharpeningModeId = config.sharpeningMode.id,
        sharpeningStrength = config.sharpeningStrength,
        debandingEnabled = config.debandingEnabled,
        debandingThreshold = config.debandingThreshold,
        debandingIterations = config.debandingIterations,
        brightness = config.brightness,
        contrast = config.contrast,
        saturation = config.saturation,
        gamma = config.gamma,
        colorTemperature = config.colorTemperature,
        hdrOutput = config.hdrOutput,
        streamParams = streamParams
    )

    companion object {
        private const val FLOAT_EPSILON = 0.005f

        fun fromShaderConfig(
            id: String,
            name: String,
            subtitle: String,
            config: ShaderConfig,
            isBuiltIn: Boolean = false,
            updatedAtMs: Long = 0L,
            streamParams: VideoStreamParams? = null
        ): VideoPreset = VideoPreset(
            id = id,
            name = name,
            subtitle = subtitle,
            isBuiltIn = isBuiltIn,
            updatedAtMs = updatedAtMs,
            forceGlPipeline = config.forceGlPipeline,
            scaleModeId = config.scaleMode.id,
            customZoom = config.customZoom,
            shadowBoostPercent = config.shadowBoostPercent,
            sharpeningModeId = config.sharpeningMode.id,
            sharpeningStrength = config.sharpeningStrength,
            debandingEnabled = config.debandingEnabled,
            debandingThreshold = config.debandingThreshold,
            debandingIterations = config.debandingIterations,
            brightness = config.brightness,
            contrast = config.contrast,
            saturation = config.saturation,
            gamma = config.gamma,
            colorTemperature = config.colorTemperature,
            hdrOutput = config.hdrOutput,
            streamParams = streamParams
        )
    }
}

object BuiltInVideoPresets {
    const val ID_ZERO_COPY = "builtin_zero_copy"
    const val ID_HANDHELD_SHARP = "builtin_handheld_sharp"
    const val ID_NIGHT_VISION = "builtin_night_vision"
    const val ID_VIVID_CINEMA = "builtin_vivid_cinema"
    const val ID_EYE_THROTTLE = "builtin_eye_throttle"
    const val ID_SPATIAL_FSR = "builtin_spatial_fsr"

    val spatialFsrPreset = VideoPreset(
        id = ID_SPATIAL_FSR,
        name = "空间超分 FSR",
        subtitle = "FSR 1.0 (EASU+RCAS) + 去色带",
        isBuiltIn = true,
        sharpeningModeId = SharpeningMode.FSR.id,
        sharpeningStrength = 0.65f,
        debandingEnabled = true,
        debandingThreshold = 0.30f
    )

    val all: List<VideoPreset> = listOf(
        VideoPreset(
            id = ID_ZERO_COPY,
            name = "原画零拷贝",
            subtitle = "HWC 直通 · 最低延迟与功耗",
            isBuiltIn = true,
            forceGlPipeline = false
        ),
        VideoPreset(
            id = ID_HANDHELD_SHARP,
            name = "掌机清晰锐化",
            subtitle = "RCAS 55% + 轻度去色带",
            isBuiltIn = true,
            sharpeningModeId = SharpeningMode.RCAS.id,
            sharpeningStrength = 0.55f,
            debandingEnabled = true,
            debandingThreshold = 0.30f
        ),
        VideoPreset(
            id = ID_NIGHT_VISION,
            name = "暗部提亮",
            subtitle = "夜战/动作 · ShadowBoost 35% + CAS",
            isBuiltIn = true,
            shadowBoostPercent = 35,
            sharpeningModeId = SharpeningMode.CAS.id,
            sharpeningStrength = 0.35f,
            debandingEnabled = true
        ),
        VideoPreset(
            id = ID_VIVID_CINEMA,
            name = "鲜艳映画",
            subtitle = "通透色彩 · 对比度/饱和度增强",
            isBuiltIn = true,
            contrast = 1.08f,
            saturation = 1.15f,
            gamma = 0.96f,
            debandingEnabled = true
        ),
        VideoPreset(
            id = ID_EYE_THROTTLE,
            name = "护眼节流伴侣",
            subtitle = "温和柔光 · 联动动态帧率节流",
            isBuiltIn = true,
            brightness = -0.04f,
            contrast = 0.96f,
            gamma = 1.04f,
            colorTemperature = 0.12f,
            streamParams = VideoStreamParams(
                resolution = "RES_1080P",
                fps = 60,
                codec = "CODEC_H265",
                bitrateKbps = 15000,
                refreshRatePolicy = "adaptive_throttle"
            )
        )
    )
}
