// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPresetStoreTest {

    @Test
    fun builtInPresetsContainAllFivePresetsAndZeroCopyUsesNoGl() {
        val store = VideoPresetStore(InMemoryVideoPresetStorage())
        val all = store.listAll()

        assertEquals(5, all.size)
        assertEquals(
            listOf(
                BuiltInVideoPresets.ID_ZERO_COPY,
                BuiltInVideoPresets.ID_HANDHELD_SHARP,
                BuiltInVideoPresets.ID_NIGHT_VISION,
                BuiltInVideoPresets.ID_VIVID_CINEMA,
                BuiltInVideoPresets.ID_EYE_THROTTLE
            ),
            all.map { it.id }
        )

        val zeroCopy = store.findById(BuiltInVideoPresets.ID_ZERO_COPY)!!
        assertFalse(zeroCopy.usesGlPipeline)
        assertTrue(zeroCopy.isBuiltIn)
        assertEquals(BuiltInVideoPresets.ID_ZERO_COPY, store.getActivePresetId())

        val handheldSharp = store.findById(BuiltInVideoPresets.ID_HANDHELD_SHARP)!!
        assertTrue(handheldSharp.usesGlPipeline)
        assertEquals(SharpeningMode.RCAS.id, handheldSharp.sharpeningModeId)
        assertEquals(0.55f, handheldSharp.sharpeningStrength, 0.0001f)
        assertTrue(handheldSharp.debandingEnabled)
        assertEquals(0.30f, handheldSharp.debandingThreshold, 0.0001f)

        val nightVision = store.findById(BuiltInVideoPresets.ID_NIGHT_VISION)!!
        assertTrue(nightVision.usesGlPipeline)
        assertEquals(35, nightVision.shadowBoostPercent)
        assertEquals(SharpeningMode.CAS.id, nightVision.sharpeningModeId)
        assertEquals(0.35f, nightVision.sharpeningStrength, 0.0001f)
        assertTrue(nightVision.debandingEnabled)

        val vividCinema = store.findById(BuiltInVideoPresets.ID_VIVID_CINEMA)!!
        assertTrue(vividCinema.usesGlPipeline)
        assertEquals(1.08f, vividCinema.contrast, 0.0001f)
        assertEquals(1.15f, vividCinema.saturation, 0.0001f)
        assertEquals(0.96f, vividCinema.gamma, 0.0001f)
        assertTrue(vividCinema.debandingEnabled)

        val eyeThrottle = store.findById(BuiltInVideoPresets.ID_EYE_THROTTLE)!!
        assertTrue(eyeThrottle.usesGlPipeline)
        assertEquals(-0.04f, eyeThrottle.brightness, 0.0001f)
        assertEquals(0.96f, eyeThrottle.contrast, 0.0001f)
        assertEquals(1.04f, eyeThrottle.gamma, 0.0001f)
        assertEquals(0.12f, eyeThrottle.colorTemperature, 0.0001f)
        assertNotNull(eyeThrottle.streamParams)
        assertEquals("adaptive_throttle", eyeThrottle.streamParams!!.refreshRatePolicy)
    }

    @Test
    fun builtInPresetsCannotBeDeletedUpdatedOrRenamed() {
        val store = VideoPresetStore(InMemoryVideoPresetStorage())

        for (builtIn in BuiltInVideoPresets.all) {
            assertTrue(store.deleteCustom(builtIn.id).isFailure)
            assertTrue(store.updateCustom(builtIn.id, ShaderConfig(contrast = 1.3f)).isFailure)
            assertTrue(store.renameCustom(builtIn.id, "New Name").isFailure)
        }

        assertEquals(5, store.listAll().size)
        assertTrue(store.listCustom().isEmpty())
    }

    @Test
    fun customCrudValidationDuplicateNamesAndCapOfTwenty() {
        var now = 1000L
        val store = VideoPresetStore(InMemoryVideoPresetStorage(), clockMs = { now })

        // Blank name rejected
        assertTrue(store.createCustom("   ", config = ShaderConfig()).isFailure)

        // Duplicate of built-in name rejected (case/whitespace insensitive)
        assertTrue(store.createCustom("  原画零拷贝 ", config = ShaderConfig()).isFailure)

        // Create custom preset
        val created = store.createCustom(
            name = "My Action",
            subtitle = "Crisp combat",
            config = ShaderConfig(
                sharpeningMode = SharpeningMode.RCAS,
                sharpeningStrength = 0.6f,
                contrast = 1.12f
            ),
            streamParams = VideoStreamParams("RES_1080P", 60, "CODEC_H265", 20000, "fixed_60"),
            activate = true
        ).getOrThrow()

        assertFalse(created.isBuiltIn)
        assertEquals(1000L, created.updatedAtMs)
        assertEquals(created.id, store.getActivePresetId())
        assertEquals(6, store.listAll().size)

        // Duplicate name rejected (case-insensitive + trimmed)
        assertTrue(store.createCustom("  my action ", config = ShaderConfig()).isFailure)

        // Update custom preset
        now = 2000L
        val updated = store.updateCustom(
            id = created.id,
            config = ShaderConfig(shadowBoostPercent = 25, saturation = 1.2f),
            streamParams = null
        ).getOrThrow()
        assertEquals(2000L, updated.updatedAtMs)
        assertEquals(25, updated.shadowBoostPercent)
        assertNull(updated.streamParams)

        // Rename custom preset (blank rejected, self-rename allowed, new name succeeds)
        assertTrue(store.renameCustom(created.id, "  ").isFailure)
        assertTrue(store.renameCustom(created.id, "原画零拷贝").isFailure)
        now = 3000L
        val renamed = store.renameCustom(created.id, "Action Boost", "Updated note").getOrThrow()
        assertEquals("Action Boost", renamed.name)
        assertEquals("Updated note", renamed.subtitle)
        assertEquals(3000L, renamed.updatedAtMs)

        // Duplicate as custom (from built-in)
        now = 4000L
        val duplicated = store.duplicateAsCustom(BuiltInVideoPresets.ID_NIGHT_VISION, "Night Copy").getOrThrow()
        assertFalse(duplicated.isBuiltIn)
        assertEquals(35, duplicated.shadowBoostPercent)
        assertEquals(2, store.listCustom().size)

        // Fill up to MAX_CUSTOM_PRESETS (20)
        for (i in 3..VideoPresetStore.MAX_CUSTOM_PRESETS) {
            val res = store.createCustom("Preset $i", config = ShaderConfig(brightness = 0.05f), activate = false)
            assertTrue("Expected preset $i to succeed", res.isSuccess)
        }
        assertEquals(VideoPresetStore.MAX_CUSTOM_PRESETS, store.listCustom().size)

        // 21st custom preset rejected
        assertTrue(store.createCustom("Preset 21", config = ShaderConfig()).isFailure)
        assertTrue(store.duplicateAsCustom(BuiltInVideoPresets.ID_ZERO_COPY, "Overflow Copy").isFailure)

        // Deleting active preset falls back to ID_ZERO_COPY
        assertTrue(store.setActivePresetId(created.id))
        assertTrue(store.deleteCustom(created.id).isSuccess)
        assertEquals(BuiltInVideoPresets.ID_ZERO_COPY, store.getActivePresetId())
        assertEquals(VideoPresetStore.MAX_CUSTOM_PRESETS - 1, store.listCustom().size)
    }

    @Test
    fun dirtyStateDetectionUsesEpsilonAndHdrFlagRules() {
        val store = VideoPresetStore(InMemoryVideoPresetStorage())
        assertTrue(store.setActivePresetId(BuiltInVideoPresets.ID_HANDHELD_SHARP))

        val active = store.getActivePreset()
        val exactConfig = active.toShaderConfig()
        assertFalse(store.isDirty(exactConfig))

        // Within 0.005f float epsilon -> still not dirty
        assertFalse(store.isDirty(exactConfig.copy(sharpeningStrength = 0.553f)))

        // Because streamParams == null on ID_HANDHELD_SHARP, hdrOutput change is ignored by default
        assertFalse(store.isDirty(exactConfig.copy(hdrOutput = true)))
        assertTrue(active.matchesShaderConfig(exactConfig.copy(hdrOutput = true), ignoreHdrOutput = true))
        assertFalse(active.matchesShaderConfig(exactConfig.copy(hdrOutput = true), ignoreHdrOutput = false))

        // Beyond epsilon -> dirty
        assertTrue(store.isDirty(exactConfig.copy(sharpeningStrength = 0.57f)))
        assertTrue(store.isDirty(exactConfig.copy(shadowBoostPercent = 10)))
    }

    @Test
    fun jsonPersistenceRoundTripAndCorruptJsonFallback() {
        val storage = InMemoryVideoPresetStorage()
        val store1 = VideoPresetStore(storage, clockMs = { 5555L })
        val created = store1.createCustom(
            name = "OLED Punch",
            subtitle = "Rich darks",
            config = ShaderConfig(
                scaleMode = ScaleMode.ZOOM_TO_FILL,
                customZoom = 1.15f,
                contrast = 1.1f,
                saturation = 1.25f,
                hdrOutput = true
            ),
            streamParams = VideoStreamParams("RES_1080P", 60, "CODEC_H265_HDR", 30000, "match_60"),
            activate = true
        ).getOrThrow()

        // Reload from same storage
        val store2 = VideoPresetStore(storage)
        assertEquals(created.id, store2.getActivePresetId())
        assertEquals(1, store2.listCustom().size)
        val restored = store2.findById(created.id)!!
        assertEquals(created, restored)
        assertEquals(ScaleMode.ZOOM_TO_FILL, restored.toShaderConfig().scaleMode)

        // Corrupt JSON falls back gracefully without throwing
        storage.putString("snapshot_json", "{not valid json!!!")
        val store3 = VideoPresetStore(storage)
        assertEquals(BuiltInVideoPresets.ID_ZERO_COPY, store3.getActivePresetId())
        assertTrue(store3.listCustom().isEmpty())
        assertEquals(5, store3.listAll().size)
    }

    @Test
    fun exportAndImportMergePreservesExistingAndSkipsConflicts() {
        val sourceStore = VideoPresetStore(InMemoryVideoPresetStorage(), clockMs = { 100L })
        val p1 = sourceStore.createCustom("Couch Cinema", config = ShaderConfig(gamma = 0.92f)).getOrThrow()
        val p2 = sourceStore.createCustom("Shared Name", config = ShaderConfig(contrast = 1.2f)).getOrThrow()
        val exported = sourceStore.exportCustomPresets()

        val targetStore = VideoPresetStore(InMemoryVideoPresetStorage(), clockMs = { 200L })
        val existingLocal = targetStore.createCustom("Local Preset", config = ShaderConfig(brightness = 0.05f)).getOrThrow()
        val conflictingLocal = targetStore.createCustom("shared name", config = ShaderConfig(contrast = 1.05f)).getOrThrow()

        // Include a forged built-in in the import payload to ensure it is filtered out
        val payloadWithBuiltIn = exported + BuiltInVideoPresets.all.first()
        targetStore.importCustomPresets(payloadWithBuiltIn, activePresetId = p1.id)

        val targetCustom = targetStore.listCustom()
        assertEquals(3, targetCustom.size)
        assertNotNull(targetStore.findById(existingLocal.id))
        assertNotNull(targetStore.findById(conflictingLocal.id))
        assertNotNull(targetStore.findById(p1.id))
        // Conflicting name with different ID should be skipped
        assertNull(targetStore.findById(p2.id))
        assertEquals(p1.id, targetStore.getActivePresetId())
    }
}
