// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.ui.stream

import android.content.Context
import android.content.SharedPreferences

enum class ControlId(val key: String, val label: String) {
    LS("ls", "LS"),
    RS("rs", "RS"),
    DPAD("dpad", "D-Pad"),
    FACE("face", "△○×□"),
    L2("l2", "L2"),
    L1("l1", "L1"),
    R1("r1", "R1"),
    R2("r2", "R2"),
    L3("l3", "L3"),
    R3("r3", "R3")
}

data class ControlPlacement(
    val xPct: Float,
    val yPct: Float,
    val scale: Float = 1.0f
)

data class TouchLayoutConfig(
    val placements: Map<ControlId, ControlPlacement> = defaultPlacements(),
    val opacity: Float = 0.65f
) {
    fun placement(id: ControlId): ControlPlacement =
        placements[id] ?: defaultPlacements().getValue(id)

    fun withPlacement(id: ControlId, placement: ControlPlacement): TouchLayoutConfig =
        copy(
            placements = placements + (id to placement.copy(
                xPct = placement.xPct.coerceIn(0.04f, 0.96f),
                yPct = placement.yPct.coerceIn(0.06f, 0.92f),
                scale = placement.scale.coerceIn(0.6f, 1.6f)
            ))
        )

    companion object {
        fun defaultPlacements(): Map<ControlId, ControlPlacement> = mapOf(
            ControlId.LS to ControlPlacement(0.10f, 0.71f, 1.0f),
            ControlId.DPAD to ControlPlacement(0.09f, 0.36f, 1.0f),
            ControlId.FACE to ControlPlacement(0.895f, 0.45f, 1.0f),
            ControlId.RS to ControlPlacement(0.79f, 0.75f, 1.0f),
            ControlId.L2 to ControlPlacement(0.06f, 0.10f, 1.0f),
            ControlId.L1 to ControlPlacement(0.14f, 0.11f, 1.0f),
            ControlId.R1 to ControlPlacement(0.86f, 0.11f, 1.0f),
            ControlId.R2 to ControlPlacement(0.94f, 0.10f, 1.0f),
            ControlId.L3 to ControlPlacement(0.185f, 0.56f, 1.0f),
            ControlId.R3 to ControlPlacement(0.705f, 0.56f, 1.0f)
        )

        fun default(): TouchLayoutConfig = TouchLayoutConfig(
            placements = defaultPlacements(),
            opacity = 0.65f
        )
    }
}

class TouchLayoutPreferences(context: Context) {

    companion object {
        private const val PREF_NAME = "chiaki_touch_layout_prefs"
        private const val KEY_OPACITY = "opacity"
    }

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun load(): TouchLayoutConfig {
        val defaults = TouchLayoutConfig.defaultPlacements()
        val map = ControlId.entries.associateWith { id ->
            val def = defaults.getValue(id)
            ControlPlacement(
                xPct = prefs.getFloat("${id.key}_x", def.xPct).coerceIn(0.04f, 0.96f),
                yPct = prefs.getFloat("${id.key}_y", def.yPct).coerceIn(0.06f, 0.92f),
                scale = prefs.getFloat("${id.key}_s", def.scale).coerceIn(0.6f, 1.6f)
            )
        }
        val opacity = prefs.getFloat(KEY_OPACITY, 0.65f).coerceIn(0.25f, 1.0f)
        return TouchLayoutConfig(placements = map, opacity = opacity)
    }

    fun save(config: TouchLayoutConfig) {
        val editor = prefs.edit()
            .putFloat(KEY_OPACITY, config.opacity.coerceIn(0.25f, 1.0f))
        ControlId.entries.forEach { id ->
            val p = config.placement(id)
            editor.putFloat("${id.key}_x", p.xPct)
            editor.putFloat("${id.key}_y", p.yPct)
            editor.putFloat("${id.key}_s", p.scale)
        }
        editor.apply()
    }

    fun reset(): TouchLayoutConfig {
        prefs.edit().clear().apply()
        return TouchLayoutConfig.default()
    }
}
