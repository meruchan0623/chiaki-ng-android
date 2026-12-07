// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.common

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.preference.PreferenceManager
import com.metallic.chiaki.R
import com.metallic.chiaki.lib.Codec
import com.metallic.chiaki.lib.ConnectVideoProfile
import com.metallic.chiaki.lib.VideoFPSPreset
import com.metallic.chiaki.lib.VideoResolutionPreset
import com.metallic.chiaki.runtime.RuntimeKnobsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.min

class Preferences(context: Context)
{
	enum class Resolution(val value: String, @StringRes val title: Int, val preset: VideoResolutionPreset)
	{
		RES_360P("360p", R.string.preferences_resolution_title_360p, VideoResolutionPreset.RES_360P),
		RES_540P("540p", R.string.preferences_resolution_title_540p, VideoResolutionPreset.RES_540P),
		RES_720P("720p", R.string.preferences_resolution_title_720p, VideoResolutionPreset.RES_720P),
		RES_1080P("1080p", R.string.preferences_resolution_title_1080p, VideoResolutionPreset.RES_1080P),
	}

	enum class FPS(val value: String, @StringRes val title: Int, val preset: VideoFPSPreset)
	{
		FPS_30("30", R.string.preferences_fps_title_30, VideoFPSPreset.FPS_30),
		FPS_60("60", R.string.preferences_fps_title_60, VideoFPSPreset.FPS_60)
	}

	enum class Codec(val value: String, @StringRes val title: Int, val codec: com.metallic.chiaki.lib.Codec)
	{
		CODEC_H264("h264", R.string.preferences_codec_title_h264, com.metallic.chiaki.lib.Codec.CODEC_H264),
		CODEC_H265("h265", R.string.preferences_codec_title_h265, com.metallic.chiaki.lib.Codec.CODEC_H265),
		CODEC_H265_HDR("h265_hdr", R.string.preferences_codec_title_h265_hdr, com.metallic.chiaki.lib.Codec.CODEC_H265_HDR)
	}

	companion object
	{
		val resolutionDefault = Resolution.RES_720P
		val resolutionAll = Resolution.values()
		val fpsDefault = FPS.FPS_60
		val fpsAll = FPS.values()
		val codecDefault = Codec.CODEC_H265
		val codecAll = Codec.values()
	}

	private val appContext = context.applicationContext
	private val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(appContext)
	private val sharedPreferenceChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
		when(key)
		{
			resolutionKey -> _bitrateAutoFlow.value = bitrateAuto
		}
	}.also { sharedPreferences.registerOnSharedPreferenceChangeListener(it) }

	private val resources = context.resources

	val discoveryEnabledKey get() = resources.getString(R.string.preferences_discovery_enabled_key)
	var discoveryEnabled
		get() = sharedPreferences.getBoolean(discoveryEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(discoveryEnabledKey, value).apply() }

	val onScreenControlsEnabledKey get() = resources.getString(R.string.preferences_on_screen_controls_enabled_key)
	var onScreenControlsEnabled
		get() = sharedPreferences.getBoolean(onScreenControlsEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(onScreenControlsEnabledKey, value).apply() }

	val touchpadOnlyEnabledKey get() = resources.getString(R.string.preferences_touchpad_only_enabled_key)
	var touchpadOnlyEnabled
		get() = sharedPreferences.getBoolean(touchpadOnlyEnabledKey, false)
		set(value) { sharedPreferences.edit().putBoolean(touchpadOnlyEnabledKey, value).apply() }

	val rumbleEnabledKey get() = resources.getString(R.string.preferences_rumble_enabled_key)
	var rumbleEnabled
		get() = sharedPreferences.getBoolean(rumbleEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(rumbleEnabledKey, value).apply() }

	var rumbleGain: Float
		get() = sharedPreferences.getFloat("rumble_gain", 1.0f).coerceIn(0.0f, 2.0f)
		set(value) {
			val clamped = if (value.isFinite()) value.coerceIn(0.0f, 2.0f) else 1.0f
			sharedPreferences.edit().putFloat("rumble_gain", clamped).apply()
		}

	val motionEnabledKey get() = resources.getString(R.string.preferences_motion_enabled_key)
	var motionEnabled
		get() = sharedPreferences.getBoolean(motionEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(motionEnabledKey, value).apply() }

	val buttonHapticEnabledKey get() = resources.getString(R.string.preferences_button_haptic_enabled_key)
	var buttonHapticEnabled
		get() = sharedPreferences.getBoolean(buttonHapticEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(buttonHapticEnabledKey, value).apply() }

	val logVerboseKey get() = resources.getString(R.string.preferences_log_verbose_key)
	var logVerbose
		get() = sharedPreferences.getBoolean(logVerboseKey, false)
		set(value) { sharedPreferences.edit().putBoolean(logVerboseKey, value).apply() }

	val swapCrossMoonKey get() = resources.getString(R.string.preferences_swap_cross_moon_key)
	var swapCrossMoon
		get() = sharedPreferences.getBoolean(swapCrossMoonKey, false)
		set(value) { sharedPreferences.edit().putBoolean(swapCrossMoonKey, value).apply() }

	val promptSleepOnDisconnectKey get() = resources.getString(R.string.preferences_prompt_sleep_on_disconnect_key)
	var promptSleepOnDisconnect: Boolean
		get() = sharedPreferences.getBoolean(promptSleepOnDisconnectKey, true)
		set(value) { sharedPreferences.edit().putBoolean(promptSleepOnDisconnectKey, value).apply() }

	var audioBufferSize: Int
		get() = sharedPreferences.getInt("audio_buffer_size", 9600).coerceIn(4800, 38400)
		set(value) { sharedPreferences.edit().putInt("audio_buffer_size", value.coerceIn(4800, 38400)).apply() }

	var dualSenseDirectUsb: Boolean
		get() = sharedPreferences.getBoolean("dualsense_direct_usb", true)
		set(value) { sharedPreferences.edit().putBoolean("dualsense_direct_usb", value).apply() }

	var bluetoothTriggerHaptics: Boolean
		get() = sharedPreferences.getBoolean("bluetooth_trigger_haptics", true)
		set(value) { sharedPreferences.edit().putBoolean("bluetooth_trigger_haptics", value).apply() }

	var streamerMode: Boolean
		get() = sharedPreferences.getBoolean("streamer_mode", false)
		set(value) { sharedPreferences.edit().putBoolean("streamer_mode", value).apply() }

	var menuShortcutEnabled: Boolean
		get() = sharedPreferences.getBoolean("menu_shortcut_enabled", true)
		set(value) { sharedPreferences.edit().putBoolean("menu_shortcut_enabled", value).apply() }

	var backgroundMode: String
		get() = RuntimeKnobsStore.normalizeBackgroundMode(sharedPreferences.getString("background_mode", "pip"))
		set(value) {
			val normalized = RuntimeKnobsStore.normalizeBackgroundMode(value)
			sharedPreferences.edit().putString("background_mode", normalized).apply()
			RuntimeKnobsStore(appContext).syncBackgroundModeFromPreferences(normalized)
		}

	fun toProfileSettings(existing: ProfileSettings = ProfileSettings()): ProfileSettings =
		existing.copy(
			resolution = resolution.value,
			fps = fps.value,
			bitrate = bitrate,
			codec = codec.value,
			audioBufferSize = audioBufferSize,
			discoveryEnabled = discoveryEnabled,
			onScreenControlsEnabled = onScreenControlsEnabled,
			touchpadOnlyEnabled = touchpadOnlyEnabled,
			rumbleEnabled = rumbleEnabled,
			rumbleGain = rumbleGain,
			motionEnabled = motionEnabled,
			buttonHapticEnabled = buttonHapticEnabled,
			swapCrossMoon = swapCrossMoon,
			logVerbose = logVerbose,
			dualSenseDirectUsb = dualSenseDirectUsb,
			bluetoothTriggerHaptics = bluetoothTriggerHaptics,
			menuShortcutEnabled = menuShortcutEnabled,
			streamerMode = streamerMode,
			backgroundMode = backgroundMode,
			promptSleepOnDisconnect = promptSleepOnDisconnect
		)

	fun applyProfileSettings(settings: ProfileSettings) {
		Resolution.entries.firstOrNull { it.value == settings.resolution }?.let { resolution = it }
		FPS.entries.firstOrNull { it.value == settings.fps }?.let { fps = it }
		bitrate = settings.bitrate
		Codec.entries.firstOrNull { it.value == settings.codec }?.let { codec = it }
		audioBufferSize = settings.audioBufferSize
		discoveryEnabled = settings.discoveryEnabled
		onScreenControlsEnabled = settings.onScreenControlsEnabled
		touchpadOnlyEnabled = settings.touchpadOnlyEnabled
		rumbleEnabled = settings.rumbleEnabled
		rumbleGain = settings.rumbleGain
		motionEnabled = settings.motionEnabled
		buttonHapticEnabled = settings.buttonHapticEnabled
		swapCrossMoon = settings.swapCrossMoon
		logVerbose = settings.logVerbose
		dualSenseDirectUsb = settings.dualSenseDirectUsb
		bluetoothTriggerHaptics = settings.bluetoothTriggerHaptics
		menuShortcutEnabled = settings.menuShortcutEnabled
		streamerMode = settings.streamerMode
		backgroundMode = settings.backgroundMode
		promptSleepOnDisconnect = settings.promptSleepOnDisconnect
	}

	val resolutionKey get() = resources.getString(R.string.preferences_resolution_key)
	var resolution
		get() = sharedPreferences.getString(resolutionKey, resolutionDefault.value)?.let { value ->
			Resolution.values().firstOrNull { it.value == value }
		} ?: resolutionDefault
		set(value) { sharedPreferences.edit().putString(resolutionKey, value.value).apply() }

	val fpsKey get() = resources.getString(R.string.preferences_fps_key)
	var fps
		get() = sharedPreferences.getString(fpsKey, fpsDefault.value)?.let { value ->
			FPS.values().firstOrNull { it.value == value }
		}  ?: fpsDefault
		set(value) { sharedPreferences.edit().putString(fpsKey, value.value).apply() }

	fun validateBitrate(bitrate: Int) = max(2000, min(50000, bitrate))
	val bitrateKey get() = resources.getString(R.string.preferences_bitrate_key)
	var bitrate
		get() = sharedPreferences.getInt(bitrateKey, 0).let { if(it == 0) null else validateBitrate(it) }
		set(value) { sharedPreferences.edit().putInt(bitrateKey, if(value != null) validateBitrate(value) else 0).apply() }
	val bitrateAuto get() = videoProfileDefaultBitrate.bitrate
	private val _bitrateAutoFlow by lazy { MutableStateFlow(bitrateAuto) }
	val bitrateAutoFlow: StateFlow<Int> get() = _bitrateAutoFlow.asStateFlow()

	val codecKey get() = resources.getString(R.string.preferences_codec_key)
	var codec
		get() = sharedPreferences.getString(codecKey, codecDefault.value)?.let { value ->
			Codec.values().firstOrNull { it.value == value }
		}  ?: codecDefault
		set(value) { sharedPreferences.edit().putString(codecKey, value.value).apply() }

	private val videoProfileDefaultBitrate get() = ConnectVideoProfile.preset(resolution.preset, fps.preset, codec.codec)
	val videoProfile get() = videoProfileDefaultBitrate.let {
		val bitrate = bitrate
		if(bitrate == null)
			it
		else
			it.copy(bitrate = bitrate)
	}
}