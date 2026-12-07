// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.remote

import androidx.sqlite.db.SupportSQLiteDatabase
import com.metallic.chiaki.common.InMemoryProfileStore
import com.metallic.chiaki.common.MIGRATION_2_3
import com.metallic.chiaki.common.MacAddress
import com.metallic.chiaki.common.ProfileManager
import com.metallic.chiaki.common.ProfileSettings
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.common.SerializedManualHost
import com.metallic.chiaki.common.SerializedProfile
import com.metallic.chiaki.common.SerializedRegisteredHost
import com.metallic.chiaki.common.SerializedRuntimeKnobs
import com.metallic.chiaki.common.SerializedSettings
import com.metallic.chiaki.common.SerializedShaderConfig
import com.metallic.chiaki.common.deserializeSettingsFromJson
import com.metallic.chiaki.common.serializeSettingsToJson
import com.metallic.chiaki.lib.Target
import com.metallic.chiaki.render.ScaleMode
import com.metallic.chiaki.render.ShaderConfig
import com.metallic.chiaki.render.SharpeningMode
import com.metallic.chiaki.render.VideoPreset
import com.metallic.chiaki.render.VideoStreamParams
import com.metallic.chiaki.runtime.RuntimeKnobs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Proxy

class SettingsAndMigrationTest
{
	@Test
	fun roomMigration2To3AddsConsolePinAndHiddenHostColumns()
	{
		val executedSql = mutableListOf<String>()
		val fakeDb = Proxy.newProxyInstance(
			SupportSQLiteDatabase::class.java.classLoader,
			arrayOf(SupportSQLiteDatabase::class.java)
		) { _, method, args ->
			if(method.name == "execSQL" && args != null && args.isNotEmpty())
				executedSql.add(args[0] as String)
			null
		} as SupportSQLiteDatabase

		assertEquals(2, MIGRATION_2_3.startVersion)
		assertEquals(3, MIGRATION_2_3.endVersion)
		MIGRATION_2_3.migrate(fakeDb)

		assertEquals(2, executedSql.size)
		assertTrue(executedSql[0].contains("ALTER TABLE registered_host ADD COLUMN console_pin TEXT"))
		assertTrue(executedSql[1].contains("ALTER TABLE registered_host ADD COLUMN hidden_host INTEGER NOT NULL DEFAULT 0"))
	}

	@Test
	fun registeredHostEqualityIncludesConsolePinAndHiddenHost()
	{
		val mac = MacAddress(byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0x11, 0x22, 0x33))
		val base = RegisteredHost(
			id = 1L,
			target = Target.PS5_1,
			apSsid = "PS5-AP",
			apBssid = "00:11:22:33:44:55",
			apKey = "secret",
			apName = "LivingRoom",
			serverMac = mac,
			serverNickname = "PS5 Pro",
			rpRegistKey = "12345678".toByteArray(),
			rpKeyType = 2,
			rpKey = ByteArray(16) { it.toByte() },
			consolePin = "0420",
			hiddenHost = false
		)
		val same = base.copy()
		val diffPin = base.copy(consolePin = "9999")
		val diffHidden = base.copy(hiddenHost = true)

		assertEquals(base, same)
		assertEquals(base.hashCode(), same.hashCode())
		assertNotEquals(base, diffPin)
		assertNotEquals(base, diffHidden)
	}

	@Test
	fun serializedSettingsJsonRoundTripZeroLoss()
	{
		val mac = MacAddress(byteArrayOf(0x01, 0x23, 0x45, 0x67, 0x89.toByte(), 0xAB.toByte()))
		val registKey = byteArrayOf(0x31, 0x32, 0x33, 0x34, 0x00, 0x00, 0x00, 0x00)
		val rpKey = ByteArray(16) { (it * 7).toByte() }

		val original = SerializedSettings(
			registeredHosts = listOf(
				SerializedRegisteredHost(
					target = Target.PS5_1,
					apSsid = "PS5-SSID",
					apBssid = "AA:BB:CC:DD:EE:FF",
					apKey = "ap-pass",
					apName = "PS5-Home",
					serverMac = mac,
					serverNickname = "My PS5",
					rpRegistKey = registKey,
					rpKeyType = 3,
					rpKey = rpKey,
					consolePin = "1337",
					hiddenHost = true
				)
			),
			manualHosts = listOf(
				SerializedManualHost(host = "192.168.1.50", serverMac = mac),
				SerializedManualHost(host = "10.0.0.8", serverMac = null)
			),
			profiles = listOf(
				SerializedProfile(
					name = "default",
					settings = ProfileSettings(resolution = "1080p", fps = "60", bitrate = 25000, codec = "h265")
				),
				SerializedProfile(
					name = "travel",
					settings = ProfileSettings(
						resolution = "720p",
						fps = "30",
						bitrate = 8000,
						codec = "h264",
						rumbleEnabled = false,
						dualSenseDirectUsb = false,
						bluetoothTriggerHaptics = false,
						menuShortcutEnabled = false,
						streamerMode = true,
						backgroundMode = "keepalive_60s",
						promptSleepOnDisconnect = false,
						psnAuthToken = "tok_abc",
						psnRefreshToken = "ref_xyz",
						psnAuthTokenExpiryEpochSec = 1799999999L,
						psnAccountId = "AQIDBAUGBwg="
					)
				)
			),
			activeProfile = "travel",
			videoPresets = listOf(
				VideoPreset(
					id = "custom_oled",
					name = "OLED Vivid",
					subtitle = "Dark room",
					isBuiltIn = false,
					updatedAtMs = 1700000000000L,
					scaleModeId = ScaleMode.ZOOM_TO_FILL.id,
					shadowBoostPercent = 20,
					sharpeningModeId = SharpeningMode.RCAS.id,
					sharpeningStrength = 0.65f,
					debandingEnabled = true,
					contrast = 1.1f,
					saturation = 1.15f,
					streamParams = VideoStreamParams("RES_1080P", 60, "CODEC_H265", 25000, "adaptive_throttle")
				)
			),
			activeVideoPresetId = "custom_oled",
			runtimeKnobs = SerializedRuntimeKnobs.fromRuntimeKnobs(
				RuntimeKnobs(
					lowLatencyMode = "standard",
					reorderTimeoutUs = 4000,
					fecEarlyFlush = false,
					audioBackend = "mediacodec",
					audioPrefillFrames = 3,
					oboeSharingMode = "exclusive",
					backgroundMode = "keepalive_60s",
					forceGlPipeline = true,
					recvmmsgEnabled = false,
					refreshRatePolicy = "balanced"
				)
			),
			shaderConfig = SerializedShaderConfig.fromShaderConfig(
				ShaderConfig(
					forceGlPipeline = true,
					scaleMode = ScaleMode.ZOOM_TO_FILL,
					customZoom = 1.2f,
					shadowBoostPercent = 25,
					sharpeningMode = SharpeningMode.RCAS,
					sharpeningStrength = 0.7f,
					debandingEnabled = true,
					hdrOutput = true
				)
			)
		)

		val json = serializeSettingsToJson(original)
		val restored = deserializeSettingsFromJson(json)

		assertEquals(original, restored)
		assertArrayEquals(registKey, restored.registeredHosts[0].rpRegistKey)
		assertArrayEquals(rpKey, restored.registeredHosts[0].rpKey)
		assertEquals("1337", restored.registeredHosts[0].consolePin)
		assertTrue(restored.registeredHosts[0].hiddenHost)
		assertEquals("travel", restored.activeProfile)
		assertEquals(2, restored.profiles.size)
		assertFalse(restored.profiles[1].settings.dualSenseDirectUsb)
		assertFalse(restored.profiles[1].settings.bluetoothTriggerHaptics)
		assertFalse(restored.profiles[1].settings.menuShortcutEnabled)
		assertTrue(restored.profiles[1].settings.streamerMode)
		assertEquals("keepalive_60s", restored.profiles[1].settings.backgroundMode)
		assertFalse(restored.profiles[1].settings.promptSleepOnDisconnect)
		assertEquals("custom_oled", restored.activeVideoPresetId)
		assertEquals(1, restored.videoPresets.size)
		assertEquals("custom_oled", restored.videoPresets[0].id)
		assertEquals("adaptive_throttle", restored.videoPresets[0].streamParams?.refreshRatePolicy)
		assertEquals("keepalive_60s", restored.runtimeKnobs?.toRuntimeKnobs()?.backgroundMode)
		assertTrue(restored.runtimeKnobs?.toRuntimeKnobs()?.forceGlPipeline == true)
		assertEquals(ScaleMode.ZOOM_TO_FILL, restored.shaderConfig?.toShaderConfig()?.scaleMode)
		assertTrue(restored.shaderConfig?.toShaderConfig()?.hdrOutput == true)
	}

	@Test
	fun deserializeLegacyV2SettingsDefaultsNewFields()
	{
		val legacyJson = """
			{
			  "format": "chiaki-settings",
			  "version": 2,
			  "settings": {
			    "registered_hosts": [
			      {
			        "target": "PS4_10",
			        "ap_ssid": null,
			        "ap_bssid": null,
			        "ap_key": null,
			        "ap_name": null,
			        "server_mac": "01:02:03:04:05:06",
			        "server_nickname": "OldPS4",
			        "rp_regist_key": "MTIzNA==",
			        "rp_key_type": 1,
			        "rp_key": "AAAAAAAAAAAAAAAAAAAAAA=="
			      }
			    ],
			    "manual_hosts": []
			  }
			}
		""".trimIndent()

		val parsed = deserializeSettingsFromJson(legacyJson)
		assertEquals(1, parsed.registeredHosts.size)
		assertEquals("OldPS4", parsed.registeredHosts[0].serverNickname)
		assertEquals(null, parsed.registeredHosts[0].consolePin)
		assertFalse(parsed.registeredHosts[0].hiddenHost)
		assertEquals(ProfileManager.DEFAULT_PROFILE, parsed.activeProfile)
		assertTrue(parsed.profiles.isEmpty())
		assertTrue(parsed.videoPresets.isEmpty())
		assertNull(parsed.activeVideoPresetId)
		assertNull(parsed.runtimeKnobs)
		assertNull(parsed.shaderConfig)
	}

	@Test
	fun deserializeLegacyV3ProfileDefaultsControllerAndBackgroundFields()
	{
		val legacyV3Json = """
			{
			  "format": "chiaki-settings",
			  "version": 3,
			  "settings": {
			    "registered_hosts": [],
			    "manual_hosts": [],
			    "profiles": [
			      {
			        "name": "default",
			        "settings": {
			          "resolution": "1080p",
			          "fps": "60",
			          "codec": "h265"
			        }
			      }
			    ],
			    "active_profile": "default"
			  }
			}
		""".trimIndent()

		val parsed = deserializeSettingsFromJson(legacyV3Json)
		assertEquals(1, parsed.profiles.size)
		val p = parsed.profiles[0].settings
		assertTrue(p.dualSenseDirectUsb)
		assertTrue(p.bluetoothTriggerHaptics)
		assertTrue(p.menuShortcutEnabled)
		assertFalse(p.streamerMode)
		assertEquals("pip", p.backgroundMode)
		assertTrue(p.promptSleepOnDisconnect)
		assertNull(parsed.runtimeKnobs)
		assertNull(parsed.shaderConfig)
	}

	@Test(expected = IOException::class)
	fun deserializeRejectsInvalidFormat()
	{
		val badJson = """{"format":"wrong","version":3,"settings":{"registered_hosts":[],"manual_hosts":[]}}"""
		deserializeSettingsFromJson(badJson)
	}

	@Test
	fun profileManagerSupportsCrudSwitchAndExportImport()
	{
		val manager = ProfileManager(InMemoryProfileStore())
		assertEquals(listOf("default"), manager.listProfiles())
		assertEquals("default", manager.getCurrentProfile())

		assertTrue(manager.createProfile("hdr-couch", ProfileSettings(resolution = "1080p", bitrate = 35000)))
		assertFalse(manager.createProfile("hdr-couch"))
		assertTrue(manager.setCurrentProfile("hdr-couch"))
		assertEquals("hdr-couch", manager.getCurrentProfile())
		assertEquals(35000, manager.getProfileSettings().bitrate)

		// Default profile cannot be deleted
		assertFalse(manager.deleteProfile("default"))

		val exported = manager.exportProfiles()
		val restoredManager = ProfileManager(InMemoryProfileStore())
		restoredManager.importProfiles(exported, "hdr-couch")
		assertEquals("hdr-couch", restoredManager.getCurrentProfile())
		assertEquals(35000, restoredManager.getProfileSettings("hdr-couch").bitrate)

		// Deleting active profile falls back to default
		assertTrue(restoredManager.deleteProfile("hdr-couch"))
		assertEquals("default", restoredManager.getCurrentProfile())
	}
}
