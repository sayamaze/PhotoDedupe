package com.photodedupe.app.data

import android.content.Context
import com.photodedupe.app.engine.VisualFingerprint
import com.photodedupe.app.model.DuplicateGroup
import com.photodedupe.app.model.DuplicateMatchKind
import com.photodedupe.app.model.GroupSortOrder
import com.photodedupe.app.model.MediaType
import com.photodedupe.app.model.PhotoItem
import com.photodedupe.app.model.RetentionDimensionRule
import com.photodedupe.app.model.RetentionDimensionType
import com.photodedupe.app.model.RetentionPipelineConfig
import com.photodedupe.app.model.TimePreferenceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 持久化保存的上次扫描快照，冷启动时毫秒级恢复。
 */
data class CachedScanSnapshot(
    val savedAtMillis: Long,
    val totalLibraryCount: Int,
    val includeCompressedDuplicates: Boolean,
    val includeVideos: Boolean,
    val sortOrder: GroupSortOrder,
    val moveToTrash: Boolean,
    val groups: List<DuplicateGroup>,
    val clusterConfigs: Map<String, RetentionPipelineConfig>,
    val globalConfig: RetentionPipelineConfig,
    val selectedForDeletionIds: Set<Long>
)

/**
 * 单个媒体文件的增量指纹缓存条目，以 (mediaId, sizeBytes, dateModifiedSeconds) 作为失效键。
 * 重扫时未修改的媒体直接复用 SHA-256 与 256-bit 视觉指纹，大幅缩短扫描耗时。
 */
data class CachedMediaFingerprint(
    val sizeBytes: Long,
    val dateModifiedSeconds: Long,
    val sha256: String? = null,
    val visualFingerprint: VisualFingerprint? = null
)

/**
 * 本地持久化存储：
 * 1. scan_snapshot_v1.json：保存上次完整扫描结果、分组独立规则与勾选状态，冷启动秒恢复。
 * 2. media_fingerprints_v1.json：保存增量 SHA-256 与 256-bit 视觉指纹缓存，显著加速重新扫描。
 */
class ScanResultCacheStore(private val storageDir: File) {

    constructor(context: Context) : this(context.filesDir)

    private val snapshotFile: File
        get() = File(storageDir, "scan_snapshot_v1.json")

    private val fingerprintFile: File
        get() = File(storageDir, "media_fingerprints_v1.json")

    suspend fun loadSnapshot(): CachedScanSnapshot? = withContext(Dispatchers.IO) {
        if (!snapshotFile.exists()) return@withContext null
        runCatching {
            val raw = snapshotFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) return@withContext null
            parseSnapshot(JSONObject(raw))
        }.getOrNull()
    }

    suspend fun saveSnapshot(snapshot: CachedScanSnapshot) = withContext(Dispatchers.IO) {
        runCatching {
            if (!storageDir.exists()) storageDir.mkdirs()
            val json = serializeSnapshot(snapshot).toString()
            val tmp = File(storageDir, "scan_snapshot_v1.json.tmp")
            tmp.writeText(json, Charsets.UTF_8)
            tmp.renameTo(snapshotFile)
        }
    }

    suspend fun loadFingerprints(): Map<Long, CachedMediaFingerprint> = withContext(Dispatchers.IO) {
        if (!fingerprintFile.exists()) return@withContext emptyMap()
        runCatching {
            val raw = fingerprintFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) return@withContext emptyMap()
            val arr = JSONArray(raw)
            val map = HashMap<Long, CachedMediaFingerprint>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.getLong("id")
                val size = obj.getLong("size")
                val mod = obj.getLong("mod")
                val sha = obj.optString("sha").takeIf { it.isNotBlank() }
                val fp = if (obj.has("b0")) {
                    VisualFingerprint(
                        bits0 = obj.getLong("b0"),
                        bits1 = obj.getLong("b1"),
                        bits2 = obj.getLong("b2"),
                        bits3 = obj.getLong("b3"),
                        meanY = obj.getInt("my"),
                        meanCb = obj.getInt("mcb"),
                        meanCr = obj.getInt("mcr")
                    )
                } else {
                    null
                }
                map[id] = CachedMediaFingerprint(
                    sizeBytes = size,
                    dateModifiedSeconds = mod,
                    sha256 = sha,
                    visualFingerprint = fp
                )
            }
            map
        }.getOrDefault(emptyMap())
    }

    suspend fun saveFingerprints(entries: Map<Long, CachedMediaFingerprint>) = withContext(Dispatchers.IO) {
        runCatching {
            if (!storageDir.exists()) storageDir.mkdirs()
            val arr = JSONArray()
            for ((id, entry) in entries) {
                arr.put(
                    JSONObject().apply {
                        put("id", id)
                        put("size", entry.sizeBytes)
                        put("mod", entry.dateModifiedSeconds)
                        if (!entry.sha256.isNullOrBlank()) put("sha", entry.sha256)
                        entry.visualFingerprint?.let { fp ->
                            put("b0", fp.bits0)
                            put("b1", fp.bits1)
                            put("b2", fp.bits2)
                            put("b3", fp.bits3)
                            put("my", fp.meanY)
                            put("mcb", fp.meanCb)
                            put("mcr", fp.meanCr)
                        }
                    }
                )
            }
            val tmp = File(storageDir, "media_fingerprints_v1.json.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            tmp.renameTo(fingerprintFile)
        }
    }

    private fun serializeSnapshot(snapshot: CachedScanSnapshot): JSONObject {
        return JSONObject().apply {
            put("configSchemaVersion", CURRENT_CONFIG_SCHEMA_VERSION)
            put("savedAtMillis", snapshot.savedAtMillis)
            put("totalLibraryCount", snapshot.totalLibraryCount)
            put("includeCompressedDuplicates", snapshot.includeCompressedDuplicates)
            put("includeVideos", snapshot.includeVideos)
            put("sortOrder", snapshot.sortOrder.name)
            put("moveToTrash", snapshot.moveToTrash)
            put("globalConfig", serializeConfig(snapshot.globalConfig))

            val groupsArr = JSONArray()
            snapshot.groups.forEach { group ->
                groupsArr.put(
                    JSONObject().apply {
                        put("groupId", group.groupId)
                        put("matchKind", group.matchKind.name)
                        put("recommendedKeepId", group.recommendedKeepId)
                        put("keepReasonBadges", JSONArray(group.keepReasonBadges))
                        val itemsArr = JSONArray()
                        group.items.forEach { item -> itemsArr.put(serializePhotoItem(item)) }
                        put("items", itemsArr)
                    }
                )
            }
            put("groups", groupsArr)

            val clusterConfigsObj = JSONObject()
            snapshot.clusterConfigs.forEach { (key, cfg) ->
                clusterConfigsObj.put(key, serializeConfig(cfg))
            }
            put("clusterConfigs", clusterConfigsObj)

            val selectedArr = JSONArray()
            snapshot.selectedForDeletionIds.forEach { selectedArr.put(it) }
            put("selectedForDeletionIds", selectedArr)
        }
    }

    private fun parseSnapshot(obj: JSONObject): CachedScanSnapshot {
        val groupsArr = obj.optJSONArray("groups") ?: JSONArray()
        val groups = ArrayList<DuplicateGroup>(groupsArr.length())
        for (i in 0 until groupsArr.length()) {
            val gObj = groupsArr.getJSONObject(i)
            val itemsArr = gObj.optJSONArray("items") ?: JSONArray()
            val items = ArrayList<PhotoItem>(itemsArr.length())
            for (j in 0 until itemsArr.length()) {
                items.add(parsePhotoItem(itemsArr.getJSONObject(j)))
            }
            if (items.size <= 1) continue
            val badgesArr = gObj.optJSONArray("keepReasonBadges") ?: JSONArray()
            val badges = List(badgesArr.length()) { idx -> badgesArr.optString(idx) }.filter { it.isNotBlank() }
            val matchKind = runCatching {
                DuplicateMatchKind.valueOf(gObj.optString("matchKind", DuplicateMatchKind.EXACT_FILE.name))
            }.getOrDefault(DuplicateMatchKind.EXACT_FILE)
            groups.add(
                DuplicateGroup(
                    groupId = gObj.getString("groupId"),
                    matchKind = matchKind,
                    items = items,
                    recommendedKeepId = gObj.optLong("recommendedKeepId", items.first().id),
                    keepReasonBadges = badges
                )
            )
        }

        val clusterConfigs = LinkedHashMap<String, RetentionPipelineConfig>()
        val cfgMapObj = obj.optJSONObject("clusterConfigs")
        if (cfgMapObj != null) {
            val keys = cfgMapObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                cfgMapObj.optJSONObject(key)?.let { cfgJson ->
                    clusterConfigs[key] = parseConfig(cfgJson)
                }
            }
        }

        val selectedIds = HashSet<Long>()
        val selectedArr = obj.optJSONArray("selectedForDeletionIds")
        if (selectedArr != null) {
            for (i in 0 until selectedArr.length()) {
                selectedIds.add(selectedArr.getLong(i))
            }
        }

        val sortOrder = runCatching {
            GroupSortOrder.valueOf(obj.optString("sortOrder", GroupSortOrder.RECLAIMABLE_DESC.name))
        }.getOrDefault(GroupSortOrder.RECLAIMABLE_DESC)

        val schemaVersion = obj.optInt("configSchemaVersion", 1)
        val parsedGlobalConfig = if (schemaVersion < CURRENT_CONFIG_SCHEMA_VERSION) {
            // 升级配置版本时保留扫描结果，但将默认全局规则迁移为最新默认顺序与开关
            RetentionPipelineConfig()
        } else {
            obj.optJSONObject("globalConfig")?.let { parseConfig(it) } ?: RetentionPipelineConfig()
        }

        return CachedScanSnapshot(
            savedAtMillis = obj.optLong("savedAtMillis", 0L),
            totalLibraryCount = obj.optInt("totalLibraryCount", 0),
            includeCompressedDuplicates = obj.optBoolean("includeCompressedDuplicates", true),
            includeVideos = obj.optBoolean("includeVideos", true),
            sortOrder = sortOrder,
            moveToTrash = obj.optBoolean("moveToTrash", true),
            groups = groups,
            clusterConfigs = clusterConfigs,
            globalConfig = parsedGlobalConfig,
            selectedForDeletionIds = selectedIds
        )
    }

    private fun serializePhotoItem(item: PhotoItem): JSONObject = JSONObject().apply {
        put("id", item.id)
        put("contentUri", item.contentUri)
        put("displayName", item.displayName)
        put("relativePath", item.relativePath)
        put("bucketName", item.bucketName)
        put("sizeBytes", item.sizeBytes)
        put("width", item.width)
        put("height", item.height)
        put("dateTakenMillis", item.dateTakenMillis)
        put("dateModifiedSeconds", item.dateModifiedSeconds)
        put("mimeType", item.mimeType)
        put("mediaType", item.mediaType.name)
        put("durationMillis", item.durationMillis)
        put("hasLocation", item.hasLocation)
        if (item.latitude != null) put("latitude", item.latitude)
        if (item.longitude != null) put("longitude", item.longitude)
        put("hasCameraExif", item.hasCameraExif)
        if (item.cameraModel != null) put("cameraModel", item.cameraModel)
        if (item.exifDateTimeMillis != null) put("exifDateTimeMillis", item.exifDateTimeMillis)
        put("exifTagCount", item.exifTagCount)
    }

    private fun parsePhotoItem(obj: JSONObject): PhotoItem {
        val mediaType = runCatching {
            MediaType.valueOf(obj.optString("mediaType", MediaType.PHOTO.name))
        }.getOrDefault(MediaType.PHOTO)
        return PhotoItem(
            id = obj.getLong("id"),
            contentUri = obj.getString("contentUri"),
            displayName = obj.optString("displayName", ""),
            relativePath = obj.optString("relativePath", ""),
            bucketName = obj.optString("bucketName", "相册"),
            sizeBytes = obj.optLong("sizeBytes", 0L),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            dateTakenMillis = obj.optLong("dateTakenMillis", 0L),
            dateModifiedSeconds = obj.optLong("dateModifiedSeconds", 0L),
            mimeType = obj.optString("mimeType", "image/jpeg"),
            mediaType = mediaType,
            durationMillis = obj.optLong("durationMillis", 0L),
            hasLocation = obj.optBoolean("hasLocation", false),
            latitude = if (obj.has("latitude")) obj.optDouble("latitude") else null,
            longitude = if (obj.has("longitude")) obj.optDouble("longitude") else null,
            hasCameraExif = obj.optBoolean("hasCameraExif", false),
            cameraModel = obj.optString("cameraModel").takeIf { it.isNotBlank() },
            exifDateTimeMillis = if (obj.has("exifDateTimeMillis")) obj.optLong("exifDateTimeMillis") else null,
            exifTagCount = obj.optInt("exifTagCount", 0)
        )
    }

    private fun serializeConfig(cfg: RetentionPipelineConfig): JSONObject = JSONObject().apply {
        val rulesArr = JSONArray()
        cfg.rules.forEach { r ->
            rulesArr.put(
                JSONObject().apply {
                    put("type", r.type.name)
                    put("enabled", r.enabled)
                }
            )
        }
        put("rules", rulesArr)
        put("preferredAlbums", JSONArray(cfg.preferredAlbums))
        put("preferCuratedAlbumByDefault", cfg.preferCuratedAlbumByDefault)
        put("stripSuffixOnKeptPhoto", cfg.stripSuffixOnKeptPhoto)
        put("timeMode", cfg.timeMode.name)
        put("protectHighResolutionOriginal", cfg.protectHighResolutionOriginal)
    }

    private fun parseConfig(obj: JSONObject): RetentionPipelineConfig {
        val rulesArr = obj.optJSONArray("rules")
        val parsedRules = ArrayList<RetentionDimensionRule>()
        val seenTypes = HashSet<RetentionDimensionType>()
        if (rulesArr != null) {
            for (i in 0 until rulesArr.length()) {
                val rObj = rulesArr.optJSONObject(i) ?: continue
                val type = runCatching {
                    RetentionDimensionType.valueOf(rObj.optString("type"))
                }.getOrNull() ?: continue
                if (seenTypes.add(type)) {
                    parsedRules.add(RetentionDimensionRule(type, rObj.optBoolean("enabled", true)))
                }
            }
        }
        // 补齐缺失的维度，保证 4 项完整
        RetentionDimensionType.entries.forEach { t ->
            if (t !in seenTypes) parsedRules.add(RetentionDimensionRule(t, true))
        }

        val albumsArr = obj.optJSONArray("preferredAlbums") ?: JSONArray()
        val preferredAlbums = List(albumsArr.length()) { idx -> albumsArr.optString(idx) }.filter { it.isNotBlank() }
        val timeMode = runCatching {
            TimePreferenceMode.valueOf(obj.optString("timeMode", TimePreferenceMode.FILENAME_MATCH_FIRST.name))
        }.getOrDefault(TimePreferenceMode.FILENAME_MATCH_FIRST)

        return RetentionPipelineConfig(
            rules = parsedRules,
            preferredAlbums = preferredAlbums,
            preferCuratedAlbumByDefault = obj.optBoolean("preferCuratedAlbumByDefault", true),
            stripSuffixOnKeptPhoto = obj.optBoolean("stripSuffixOnKeptPhoto", true),
            timeMode = timeMode,
            protectHighResolutionOriginal = obj.optBoolean("protectHighResolutionOriginal", true)
        )
    }

    companion object {
        private const val CURRENT_CONFIG_SCHEMA_VERSION = 2
    }
}
