// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.render

import android.content.Context
import android.content.SharedPreferences
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import java.util.Locale
import java.util.UUID

interface VideoPresetStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

class SharedPreferencesVideoPresetStorage(context: Context) : VideoPresetStorage {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    companion object {
        private const val PREF_NAME = "chiaki_video_presets"
    }
}

class InMemoryVideoPresetStorage : VideoPresetStorage {
    private val values = linkedMapOf<String, String>()

    override fun getString(key: String): String? = values[key]

    override fun putString(key: String, value: String) {
        values[key] = value
    }
}

@JsonClass(generateAdapter = true)
internal data class VideoPresetStoreSnapshot(
    val version: Int = 1,
    val activePresetId: String = BuiltInVideoPresets.ID_ZERO_COPY,
    val customPresets: List<VideoPreset> = emptyList()
)

class VideoPresetStore(
    private val storage: VideoPresetStorage,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    constructor(context: Context) : this(SharedPreferencesVideoPresetStorage(context))

    companion object {
        const val MAX_CUSTOM_PRESETS = 20
        private const val KEY_SNAPSHOT = "snapshot_json"
    }

    private val moshi = Moshi.Builder().build()
    private val snapshotAdapter = moshi.adapter(VideoPresetStoreSnapshot::class.java)

    private fun isBuiltInId(id: String): Boolean =
        BuiltInVideoPresets.all.any { it.id == id }

    private fun normalizeNameKey(name: String): String =
        name.trim().lowercase(Locale.ROOT)

    private fun hasDuplicateName(
        candidateName: String,
        customPresets: List<VideoPreset>,
        excludeId: String? = null
    ): Boolean {
        val key = normalizeNameKey(candidateName)
        return (BuiltInVideoPresets.all + customPresets).any { preset ->
            preset.id != excludeId && normalizeNameKey(preset.name) == key
        }
    }

    private fun sanitizeSnapshot(raw: VideoPresetStoreSnapshot): VideoPresetStoreSnapshot {
        val seenIds = hashSetOf<String>()
        val seenNames = BuiltInVideoPresets.all.map { normalizeNameKey(it.name) }.toHashSet()
        val sanitizedCustom = ArrayList<VideoPreset>(minOf(raw.customPresets.size, MAX_CUSTOM_PRESETS))

        for (preset in raw.customPresets) {
            if (sanitizedCustom.size >= MAX_CUSTOM_PRESETS) break
            if (preset.isBuiltIn || isBuiltInId(preset.id)) continue
            val id = preset.id.trim()
            val name = preset.name.trim()
            if (id.isEmpty() || name.isEmpty()) continue
            val nameKey = normalizeNameKey(name)
            if (!seenIds.add(id) || !seenNames.add(nameKey)) continue
            sanitizedCustom.add(
                preset.copy(
                    id = id,
                    name = name,
                    subtitle = preset.subtitle.trim(),
                    isBuiltIn = false
                )
            )
        }

        val activeValid = isBuiltInId(raw.activePresetId) || sanitizedCustom.any { it.id == raw.activePresetId }
        val resolvedActiveId = if (activeValid) raw.activePresetId else BuiltInVideoPresets.ID_ZERO_COPY

        return VideoPresetStoreSnapshot(
            version = 1,
            activePresetId = resolvedActiveId,
            customPresets = sanitizedCustom
        )
    }

    private fun loadSnapshot(): VideoPresetStoreSnapshot {
        val rawJson = storage.getString(KEY_SNAPSHOT)
        if (rawJson.isNullOrBlank()) return VideoPresetStoreSnapshot()
        return try {
            val parsed = snapshotAdapter.fromJson(rawJson) ?: return VideoPresetStoreSnapshot()
            sanitizeSnapshot(parsed)
        } catch (_: Exception) {
            VideoPresetStoreSnapshot()
        }
    }

    private fun saveSnapshot(snapshot: VideoPresetStoreSnapshot) {
        val sanitized = sanitizeSnapshot(snapshot)
        storage.putString(KEY_SNAPSHOT, snapshotAdapter.toJson(sanitized))
    }

    @Synchronized
    fun listAll(): List<VideoPreset> = BuiltInVideoPresets.all + loadSnapshot().customPresets

    @Synchronized
    fun listCustom(): List<VideoPreset> = loadSnapshot().customPresets

    @Synchronized
    fun findById(id: String): VideoPreset? = listAll().firstOrNull { it.id == id }

    @Synchronized
    fun getActivePresetId(): String = loadSnapshot().activePresetId

    @Synchronized
    fun getActivePreset(): VideoPreset =
        findById(getActivePresetId()) ?: BuiltInVideoPresets.all.first()

    @Synchronized
    fun setActivePresetId(id: String): Boolean {
        val snapshot = loadSnapshot()
        val exists = isBuiltInId(id) || snapshot.customPresets.any { it.id == id }
        if (!exists) return false
        saveSnapshot(snapshot.copy(activePresetId = id))
        return true
    }

    @Synchronized
    fun isDirty(currentConfig: ShaderConfig): Boolean =
        !getActivePreset().matchesShaderConfig(currentConfig)

    @Synchronized
    fun createCustom(
        name: String,
        subtitle: String = "",
        config: ShaderConfig,
        streamParams: VideoStreamParams? = null,
        activate: Boolean = true
    ): Result<VideoPreset> {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            return Result.failure(IllegalArgumentException("Preset name cannot be blank"))
        }
        val snapshot = loadSnapshot()
        if (snapshot.customPresets.size >= MAX_CUSTOM_PRESETS) {
            return Result.failure(IllegalStateException("Maximum of $MAX_CUSTOM_PRESETS custom presets reached"))
        }
        if (hasDuplicateName(trimmedName, snapshot.customPresets)) {
            return Result.failure(IllegalArgumentException("Preset name already exists: $trimmedName"))
        }
        val preset = VideoPreset.fromShaderConfig(
            id = "custom_${UUID.randomUUID()}",
            name = trimmedName,
            subtitle = subtitle.trim(),
            config = config,
            isBuiltIn = false,
            updatedAtMs = clockMs(),
            streamParams = streamParams
        )
        val nextActiveId = if (activate) preset.id else snapshot.activePresetId
        saveSnapshot(
            snapshot.copy(
                activePresetId = nextActiveId,
                customPresets = snapshot.customPresets + preset
            )
        )
        return Result.success(preset)
    }

    @Synchronized
    fun updateCustom(
        id: String,
        config: ShaderConfig,
        streamParams: VideoStreamParams? = null
    ): Result<VideoPreset> {
        if (isBuiltInId(id)) {
            return Result.failure(IllegalArgumentException("Built-in preset cannot be updated: $id"))
        }
        val snapshot = loadSnapshot()
        val index = snapshot.customPresets.indexOfFirst { it.id == id }
        if (index < 0) {
            return Result.failure(NoSuchElementException("Custom preset not found: $id"))
        }
        val updated = snapshot.customPresets[index].withShaderConfig(
            config = config,
            updatedAtMs = clockMs(),
            streamParams = streamParams
        )
        val nextList = snapshot.customPresets.toMutableList().apply {
            set(index, updated)
        }
        saveSnapshot(snapshot.copy(customPresets = nextList))
        return Result.success(updated)
    }

    @Synchronized
    fun renameCustom(
        id: String,
        newName: String,
        newSubtitle: String? = null
    ): Result<VideoPreset> {
        if (isBuiltInId(id)) {
            return Result.failure(IllegalArgumentException("Built-in preset cannot be renamed: $id"))
        }
        val trimmedName = newName.trim()
        if (trimmedName.isEmpty()) {
            return Result.failure(IllegalArgumentException("Preset name cannot be blank"))
        }
        val snapshot = loadSnapshot()
        val index = snapshot.customPresets.indexOfFirst { it.id == id }
        if (index < 0) {
            return Result.failure(NoSuchElementException("Custom preset not found: $id"))
        }
        if (hasDuplicateName(trimmedName, snapshot.customPresets, excludeId = id)) {
            return Result.failure(IllegalArgumentException("Preset name already exists: $trimmedName"))
        }
        val existing = snapshot.customPresets[index]
        val updated = existing.copy(
            name = trimmedName,
            subtitle = newSubtitle?.trim() ?: existing.subtitle,
            updatedAtMs = clockMs()
        )
        val nextList = snapshot.customPresets.toMutableList().apply {
            set(index, updated)
        }
        saveSnapshot(snapshot.copy(customPresets = nextList))
        return Result.success(updated)
    }

    @Synchronized
    fun duplicateAsCustom(sourceId: String, newName: String): Result<VideoPreset> {
        val source = findById(sourceId)
            ?: return Result.failure(NoSuchElementException("Source preset not found: $sourceId"))
        val trimmedName = newName.trim()
        if (trimmedName.isEmpty()) {
            return Result.failure(IllegalArgumentException("Preset name cannot be blank"))
        }
        val snapshot = loadSnapshot()
        if (snapshot.customPresets.size >= MAX_CUSTOM_PRESETS) {
            return Result.failure(IllegalStateException("Maximum of $MAX_CUSTOM_PRESETS custom presets reached"))
        }
        if (hasDuplicateName(trimmedName, snapshot.customPresets)) {
            return Result.failure(IllegalArgumentException("Preset name already exists: $trimmedName"))
        }
        val duplicated = source.copy(
            id = "custom_${UUID.randomUUID()}",
            name = trimmedName,
            isBuiltIn = false,
            updatedAtMs = clockMs()
        )
        saveSnapshot(snapshot.copy(customPresets = snapshot.customPresets + duplicated))
        return Result.success(duplicated)
    }

    @Synchronized
    fun deleteCustom(id: String): Result<Unit> {
        if (isBuiltInId(id)) {
            return Result.failure(IllegalArgumentException("Built-in preset cannot be deleted: $id"))
        }
        val snapshot = loadSnapshot()
        if (snapshot.customPresets.none { it.id == id }) {
            return Result.failure(NoSuchElementException("Custom preset not found: $id"))
        }
        val remaining = snapshot.customPresets.filterNot { it.id == id }
        val nextActiveId = if (snapshot.activePresetId == id) {
            BuiltInVideoPresets.ID_ZERO_COPY
        } else {
            snapshot.activePresetId
        }
        saveSnapshot(
            snapshot.copy(
                activePresetId = nextActiveId,
                customPresets = remaining
            )
        )
        return Result.success(Unit)
    }

    @Synchronized
    fun exportCustomPresets(): List<VideoPreset> = loadSnapshot().customPresets

    @Synchronized
    fun importCustomPresets(presets: List<VideoPreset>, activePresetId: String? = null) {
        val snapshot = loadSnapshot()
        val merged = snapshot.customPresets.toMutableList()

        for (incoming in presets) {
            if (incoming.isBuiltIn || isBuiltInId(incoming.id)) continue
            val trimmedId = incoming.id.trim()
            val trimmedName = incoming.name.trim()
            if (trimmedId.isEmpty() || trimmedName.isEmpty()) continue

            val normalized = incoming.copy(
                id = trimmedId,
                name = trimmedName,
                subtitle = incoming.subtitle.trim(),
                isBuiltIn = false
            )
            val existingIndex = merged.indexOfFirst { it.id == normalized.id }
            if (existingIndex >= 0) {
                if (!hasDuplicateName(normalized.name, merged, excludeId = normalized.id)) {
                    merged[existingIndex] = normalized
                }
            } else if (merged.size < MAX_CUSTOM_PRESETS && !hasDuplicateName(normalized.name, merged)) {
                merged.add(normalized)
            }
        }

        val candidateActiveId = activePresetId ?: snapshot.activePresetId
        val resolvedActiveId = if (
            isBuiltInId(candidateActiveId) || merged.any { it.id == candidateActiveId }
        ) {
            candidateActiveId
        } else {
            BuiltInVideoPresets.ID_ZERO_COPY
        }

        saveSnapshot(
            snapshot.copy(
                activePresetId = resolvedActiveId,
                customPresets = merged
            )
        )
    }
}
