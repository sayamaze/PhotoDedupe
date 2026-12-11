package com.photodedupe.app.engine

import com.photodedupe.app.data.CachedMediaFingerprint
import com.photodedupe.app.data.MediaStorePhotoRepository
import com.photodedupe.app.data.TrashBackupMetadata
import com.photodedupe.app.model.DuplicateMatchKind
import com.photodedupe.app.model.MediaType
import com.photodedupe.app.model.NamingTier
import com.photodedupe.app.model.PhotoItem
import com.photodedupe.app.model.RetentionDimensionRule
import com.photodedupe.app.model.RetentionDimensionType
import com.photodedupe.app.model.RetentionPipelineConfig
import com.photodedupe.app.model.TimePreferenceMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sin

class PhotoDedupeEngineTest {

    private class InMemoryStreamProvider(
        private val bytesByUri: Map<String, ByteArray?>,
        private val samplesByUri: Map<String, PhotoFrameSample> = emptyMap(),
        private val useEdgeFingerprint: Boolean = true
    ) : PhotoStreamProvider {

        override fun openStream(item: PhotoItem): InputStream? {
            val data = bytesByUri[item.contentUri] ?: return null
            return ByteArrayInputStream(data)
        }

        override fun readEdgeFingerprint(item: PhotoItem, edgeBytes: Int): String? {
            if (!useEdgeFingerprint) return null
            val data = bytesByUri[item.contentUri] ?: return null
            if (data.size <= edgeBytes * 2) return null
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(data, 0, edgeBytes)
            digest.update(data, data.size - edgeBytes, edgeBytes)
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        override fun loadFrameSample(item: PhotoItem): PhotoFrameSample? {
            return samplesByUri[item.contentUri]
        }
    }

    private fun photo(
        id: Long,
        relativePath: String,
        sizeBytes: Long,
        dateTakenMillis: Long,
        displayName: String = "IMG_20250501_120000_$id.jpg",
        width: Int = 4000,
        height: Int = 3000
    ): PhotoItem = PhotoItem(
        id = id,
        contentUri = "content://media/external/images/media/$id",
        displayName = displayName,
        relativePath = relativePath,
        bucketName = relativePath.trim('/').substringAfterLast('/', "相册"),
        sizeBytes = sizeBytes,
        width = width,
        height = height,
        dateTakenMillis = dateTakenMillis,
        dateModifiedSeconds = dateTakenMillis / 1000L,
        mimeType = "image/jpeg"
    )

    private fun buildSyntheticSceneSample(
        noiseAmp: Int = 0,
        localBurstPatchShift: Boolean = false
    ): PhotoFrameSample {
        val size = PhotoFrameSample.GRID_SIZE
        val total = size * size
        val y = ByteArray(total)
        val cb = ByteArray(total)
        val cr = ByteArray(total)
        for (row in 0 until size) {
            for (col in 0 until size) {
                val idx = row * size + col
                val baseY = (128 + 75 * sin(row * 0.22) * sin(col * 0.19)).toInt()
                val baseCb = (128 + 30 * sin((row + col) * 0.12)).toInt()
                val baseCr = (128 + 28 * sin((row - col) * 0.15)).toInt()
                val noise = if (noiseAmp > 0) ((idx * 17) % (noiseAmp * 2 + 1)) - noiseAmp else 0
                // 模拟连拍时画面中部人物眨眼/手势微动导致的局部 12x12 块显著变化
                val burstDelta = if (localBurstPatchShift && row in 18..29 && col in 18..29) 48 else 0
                y[idx] = (baseY + noise + burstDelta).coerceIn(0, 255).toByte()
                cb[idx] = (baseCb + noise / 2).coerceIn(0, 255).toByte()
                cr[idx] = (baseCr - noise / 2).coerceIn(0, 255).toByte()
            }
        }
        return PhotoFrameSample(size, size, y, cb, cr)
    }

    @Test
    fun `finds exact duplicates and ignores same-size different-content photos`() = runTest {
        val dupBytes = ByteArray(200_000) { (it % 251).toByte() }
        val sameSizeMiddleDiff = dupBytes.copyOf().apply {
            this[100_000] = (this[100_000].toInt() xor 0xFF).toByte()
        }
        val uniqueBytes = ByteArray(150_000) { 7 }

        val photos = listOf(
            photo(1L, "Pictures/三亚旅行/", dupBytes.size.toLong(), 1_746_086_400_000L, "IMG_20250501_120000.jpg"),
            photo(2L, "DCIM/Camera/", dupBytes.size.toLong(), 1_746_086_400_000L, "IMG_20250501_120000.jpg"),
            photo(3L, "Download/", sameSizeMiddleDiff.size.toLong(), 1_746_086_400_000L, "IMG_20250501_120001.jpg"),
            photo(4L, "DCIM/Camera/", uniqueBytes.size.toLong(), 1_746_086_400_000L, "IMG_20250501_120002.jpg")
        )

        val provider = InMemoryStreamProvider(
            mapOf(
                photos[0].contentUri to dupBytes,
                photos[1].contentUri to dupBytes.copyOf(),
                photos[2].contentUri to sameSizeMiddleDiff,
                photos[3].contentUri to uniqueBytes
            )
        )
        val engine = PhotoDedupeEngine(provider, maxParallelHashes = 2)

        val groups = engine.findDuplicates(
            photos = photos,
            defaultConfig = RetentionPipelineConfig(),
            includeMetadataDiffAndCompressed = false
        )

        assertEquals(1, groups.size)
        val group = groups.first()
        assertEquals(DuplicateMatchKind.EXACT_FILE, group.matchKind)
        // 默认整理相册（三亚旅行）优先于相机原图
        assertEquals(1L, group.recommendedKeepId)
        assertEquals(dupBytes.size.toLong(), group.reclaimableBytes)
    }

    @Test
    fun `matches compressed same-frame copy while rejecting burst shot with local movement`() = runTest {
        val original = photo(
            id = 1L,
            relativePath = "DCIM/Camera/",
            sizeBytes = 4_800_000L,
            dateTakenMillis = 1_746_086_400_000L,
            displayName = "IMG_20250501_120000.jpg",
            width = 4032,
            height = 3024
        ).copy(hasLocation = true, latitude = 18.25, longitude = 109.51)

        val wechatCompressed = photo(
            id = 2L,
            relativePath = "Pictures/WeiXin/",
            sizeBytes = 180_000L,
            dateTakenMillis = 1_746_086_500_000L,
            displayName = "mmexport1746086500000.jpg",
            width = 1440,
            height = 1080
        )

        val burstShot = photo(
            id = 3L,
            relativePath = "DCIM/Camera/",
            sizeBytes = 4_790_000L,
            dateTakenMillis = 1_746_086_400_400L,
            displayName = "IMG_20250501_120000_BURST.jpg",
            width = 4032,
            height = 3024
        )

        val originalSample = buildSyntheticSceneSample(noiseAmp = 0, localBurstPatchShift = false)
        val compressedSample = buildSyntheticSceneSample(noiseAmp = 2, localBurstPatchShift = false)
        val burstSample = buildSyntheticSceneSample(noiseAmp = 0, localBurstPatchShift = true)

        val provider = InMemoryStreamProvider(
            bytesByUri = emptyMap(),
            samplesByUri = mapOf(
                original.contentUri to originalSample,
                wechatCompressed.contentUri to compressedSample,
                burstShot.contentUri to burstSample
            )
        )
        val engine = PhotoDedupeEngine(provider, maxParallelHashes = 2)

        val groups = engine.findDuplicates(
            photos = listOf(original, wechatCompressed, burstShot),
            defaultConfig = RetentionPipelineConfig(),
            includeMetadataDiffAndCompressed = true
        )

        assertEquals(1, groups.size)
        val group = groups.single()
        assertEquals(DuplicateMatchKind.COMPRESSED_SAME_FRAME, group.matchKind)
        assertEquals(setOf(1L, 2L), group.items.map { it.id }.toSet())
        // 保留高清原图，清理微信压缩图，准确统计可释放空间为 180KB
        assertEquals(1L, group.recommendedKeepId)
        assertEquals(180_000L, group.reclaimableBytes)
    }

    @Test
    fun `strictly follows user reordered 4-dimension priority pipeline`() {
        val withLocationInCamera = photo(
            id = 1L,
            relativePath = "DCIM/Camera/",
            sizeBytes = 3_000_000L,
            dateTakenMillis = 1_746_086_400_000L,
            displayName = "IMG_20250501_120000 (1).jpg"
        ).copy(hasLocation = true, latitude = 30.27, longitude = 120.15)

        val renamedInTravelNoLocation = photo(
            id = 2L,
            relativePath = "Pictures/三亚旅行/",
            sizeBytes = 3_000_000L,
            dateTakenMillis = 1_746_172_800_000L,
            displayName = "20250501三亚旅行.jpg"
        ).copy(hasLocation = false)

        // 1. 顺序：地点 > 相册 > 命名 > 时间 -> 必须保留有地点的 1L
        val locFirst = RetentionPipelineConfig(
            rules = listOf(
                RetentionDimensionRule(RetentionDimensionType.LOCATION, true),
                RetentionDimensionRule(RetentionDimensionType.ALBUM, true),
                RetentionDimensionRule(RetentionDimensionType.NAMING, true),
                RetentionDimensionRule(RetentionDimensionType.TIMESTAMP, true)
            ),
            preferredAlbums = listOf("Pictures/三亚旅行")
        )
        assertEquals(1L, PhotoDedupeEngine.evaluateKeepDecision(listOf(withLocationInCamera, renamedInTravelNoLocation), locFirst).keepId)

        // 2. 调整顺序：相册 > 地点 > 命名 > 时间 -> 最高优是相册，直接保留 2L，绝不被后面的地点覆盖
        val albumFirst = locFirst.moveRuleUp(RetentionDimensionType.ALBUM)
        assertEquals(2L, PhotoDedupeEngine.evaluateKeepDecision(listOf(withLocationInCamera, renamedInTravelNoLocation), albumFirst).keepId)

        // 3. 调整顺序：命名 > 地点 > 相册 > 时间 -> 最高优是手动命名，直接保留 2L
        val namingFirst = RetentionPipelineConfig(
            rules = listOf(
                RetentionDimensionRule(RetentionDimensionType.NAMING, true),
                RetentionDimensionRule(RetentionDimensionType.LOCATION, true),
                RetentionDimensionRule(RetentionDimensionType.ALBUM, true),
                RetentionDimensionRule(RetentionDimensionType.TIMESTAMP, true)
            )
        )
        assertEquals(2L, PhotoDedupeEngine.evaluateKeepDecision(listOf(withLocationInCamera, renamedInTravelNoLocation), namingFirst).keepId)
    }

    @Test
    fun `recognizes chinese time-location manual rename and strips copy suffix without harming dates`() {
        assertEquals(NamingTier.USER_RENAMED_CLEAN, PhotoNameAndTimeAnalyzer.classifyFilename("20250501三亚旅行.jpg"))
        assertEquals(NamingTier.USER_RENAMED_SUFFIXED, PhotoNameAndTimeAnalyzer.classifyFilename("20250501三亚旅行 (1).jpg"))
        assertEquals("20250501三亚旅行.jpg", PhotoNameAndTimeAnalyzer.stripCopySuffix("20250501三亚旅行 (1).jpg"))

        assertEquals(NamingTier.USER_RENAMED_SUFFIXED, PhotoNameAndTimeAnalyzer.classifyFilename("2024-10-02 西湖家庭聚餐 - 副本.jpg"))
        assertEquals("2024-10-02 西湖家庭聚餐.jpg", PhotoNameAndTimeAnalyzer.stripCopySuffix("2024-10-02 西湖家庭聚餐 - 副本.jpg"))

        // 标准日期名 2025-05-01.jpg 不应误判为带 -01 副本后缀
        assertFalse(PhotoNameAndTimeAnalyzer.hasCopySuffix("2025-05-01.jpg"))
        assertEquals("2025-05-01.jpg", PhotoNameAndTimeAnalyzer.stripCopySuffix("2025-05-01.jpg"))
        assertTrue(PhotoNameAndTimeAnalyzer.hasCopySuffix("2025-05-01_1.jpg"))
        assertEquals("2025-05-01.jpg", PhotoNameAndTimeAnalyzer.stripCopySuffix("2025-05-01_1.jpg"))

        // 系统/微信默认中文前缀不应误判为用户手动改名
        assertEquals(NamingTier.CLEAN_ORIGINAL, PhotoNameAndTimeAnalyzer.classifyFilename("微信图片_20250501123000.jpg"))
        assertEquals(NamingTier.SUFFIXED_COPY, PhotoNameAndTimeAnalyzer.classifyFilename("IMG_20250501_123000_1.jpg"))
        assertEquals("IMG_20250501_123000.jpg", PhotoNameAndTimeAnalyzer.stripCopySuffix("IMG_20250501_123000_1.jpg"))
    }

    @Test
    fun `timestamp preference handles exif original, filename match, and corrupted 1970 dates`() {
        val originalDayMillis = 1_746_086_400_000L // 2025-05-01
        val migratedTodayMillis = 1_780_000_000_000L // 2026-05-29
        val corrupted1970Millis = 10_000L // 1970-01-01

        val exifOriginalPhoto = photo(
            id = 10L,
            relativePath = "Pictures/旅行/",
            sizeBytes = 2_000_000L,
            dateTakenMillis = originalDayMillis,
            displayName = "20250501三亚.jpg"
        ).copy(exifDateTimeMillis = originalDayMillis)

        val migratedSystemPhoto = photo(
            id = 11L,
            relativePath = "Pictures/旅行/",
            sizeBytes = 2_000_000L,
            dateTakenMillis = migratedTodayMillis,
            displayName = "20250501三亚.jpg"
        ).copy(exifDateTimeMillis = null)

        val corruptedPhoto = photo(
            id = 12L,
            relativePath = "Pictures/旅行/",
            sizeBytes = 2_000_000L,
            dateTakenMillis = corrupted1970Millis,
            displayName = "20250501三亚.jpg"
        ).copy(exifDateTimeMillis = null)

        val timeOnlyConfig = RetentionPipelineConfig(
            rules = listOf(RetentionDimensionRule(RetentionDimensionType.TIMESTAMP, true)),
            timeMode = TimePreferenceMode.EXIF_ORIGINAL_FIRST
        )
        assertEquals(
            10L,
            PhotoDedupeEngine.evaluateKeepDecision(
                listOf(migratedSystemPhoto, corruptedPhoto, exifOriginalPhoto),
                timeOnlyConfig
            ).keepId
        )

        // 选择“最早有效时间”时自动避开 1970 异常时间
        val earliestConfig = timeOnlyConfig.copy(timeMode = TimePreferenceMode.EARLIEST)
        assertEquals(
            10L,
            PhotoDedupeEngine.evaluateKeepDecision(
                listOf(corruptedPhoto, migratedSystemPhoto, exifOriginalPhoto),
                earliestConfig
            ).keepId
        )

        // 选择“最新有效时间”时选中较新的有效照片
        val latestConfig = timeOnlyConfig.copy(timeMode = TimePreferenceMode.LATEST)
        assertEquals(
            11L,
            PhotoDedupeEngine.evaluateKeepDecision(
                listOf(corruptedPhoto, migratedSystemPhoto, exifOriginalPhoto),
                latestConfig
            ).keepId
        )
    }

    @Test
    fun `matches compressed duplicate video while rejecting different-duration video and photo-video cross match`() = runTest {
        val originalVideo = photo(
            id = 100L,
            relativePath = "DCIM/Camera/",
            sizeBytes = 85_000_000L,
            dateTakenMillis = 1_746_086_400_000L,
            displayName = "VID_20250501_120000.mp4",
            width = 3840,
            height = 2160
        ).copy(mediaType = MediaType.VIDEO, mimeType = "video/mp4", durationMillis = 15_200L)

        val wechatCompressedVideo = photo(
            id = 101L,
            relativePath = "Pictures/WeiXin/",
            sizeBytes = 6_500_000L,
            dateTakenMillis = 1_746_086_500_000L,
            displayName = "wx_video_123.mp4",
            width = 1280,
            height = 720
        ).copy(mediaType = MediaType.VIDEO, mimeType = "video/mp4", durationMillis = 15_000L)

        val differentDurationVideo = photo(
            id = 102L,
            relativePath = "DCIM/Camera/",
            sizeBytes = 190_000_000L,
            dateTakenMillis = 1_746_086_600_000L,
            displayName = "VID_20250501_120500.mp4",
            width = 3840,
            height = 2160
        ).copy(mediaType = MediaType.VIDEO, mimeType = "video/mp4", durationMillis = 48_000L)

        val sameLookPhoto = photo(
            id = 103L,
            relativePath = "DCIM/Camera/",
            sizeBytes = 4_200_000L,
            dateTakenMillis = 1_746_086_400_000L,
            displayName = "IMG_20250501_120000.jpg",
            width = 3840,
            height = 2160
        )

        val sample = buildSyntheticSceneSample(noiseAmp = 0)
        val compressedSample = buildSyntheticSceneSample(noiseAmp = 2)
        val provider = InMemoryStreamProvider(
            bytesByUri = emptyMap(),
            samplesByUri = mapOf(
                originalVideo.contentUri to sample,
                wechatCompressedVideo.contentUri to compressedSample,
                differentDurationVideo.contentUri to sample,
                sameLookPhoto.contentUri to sample
            )
        )
        val engine = PhotoDedupeEngine(provider, maxParallelHashes = 2)
        val groups = engine.findDuplicates(
            photos = listOf(originalVideo, wechatCompressedVideo, differentDurationVideo, sameLookPhoto),
            includeMetadataDiffAndCompressed = true
        )

        assertEquals(1, groups.size)
        val group = groups.single()
        assertTrue(group.isVideoGroup)
        assertEquals(DuplicateMatchKind.COMPRESSED_SAME_FRAME, group.matchKind)
        assertEquals(setOf(100L, 101L), group.items.map { it.id }.toSet())
        assertEquals(100L, group.recommendedKeepId)
    }

    @Test
    fun `reuses incremental sha256 and visual fingerprint cache on rescan without re-reading unchanged files`() = runTest {
        val dupBytes = ByteArray(1024) { 33 }
        val p1 = photo(201L, "DCIM/Camera/", 1024L, 1_746_086_400_000L, "IMG_1.jpg")
        val p2 = photo(202L, "Pictures/旅行/", 1024L, 1_746_086_400_000L, "IMG_1.jpg")

        val openStreamCalls = AtomicInteger(0)
        val countingProvider = object : PhotoStreamProvider {
            override fun openStream(item: PhotoItem): InputStream {
                openStreamCalls.incrementAndGet()
                return ByteArrayInputStream(dupBytes)
            }
        }
        val engine = PhotoDedupeEngine(countingProvider, maxParallelHashes = 2)
        val cache = HashMap<Long, CachedMediaFingerprint>()

        val firstRun = engine.findDuplicates(
            photos = listOf(p1, p2),
            includeMetadataDiffAndCompressed = false,
            fingerprintCache = cache
        )
        assertEquals(1, firstRun.size)
        assertEquals(2, openStreamCalls.get())
        assertEquals(2, cache.size)

        // 第二次重扫：文件未修改，完全命中增量缓存，0 次磁盘流读取
        val secondRun = engine.findDuplicates(
            photos = listOf(p1, p2),
            includeMetadataDiffAndCompressed = false,
            fingerprintCache = cache
        )
        assertEquals(1, secondRun.size)
        assertEquals(2, openStreamCalls.get())
    }

    @Test
    fun `parses video ISO 6709 GPS location and UTC creation date`() {
        val loc = MediaStorePhotoRepository.parseIso6709Location("+31.2304+121.4737/")
        assertTrue(loc != null)
        assertEquals(31.2304, loc!!.first, 0.0001)
        assertEquals(121.4737, loc.second, 0.0001)

        val dateMillis = MediaStorePhotoRepository.parseVideoMetadataDate("20250501T040000.000Z")
        assertTrue(dateMillis != null && dateMillis > 0L)
    }

    @Test
    fun `prioritizes richest camera EXIF (e g Canon) and largest file size when EXIF_RICHNESS is enabled`() {
        val canonOriginal = photo(
            id = 301L,
            relativePath = "Download/",
            sizeBytes = 12_500_000L,
            dateTakenMillis = 1_746_086_400_000L,
            displayName = "IMG_8842.JPG"
        ).copy(
            hasCameraExif = true,
            cameraModel = "Canon EOS R5",
            exifTagCount = 11
        )

        val strippedCopyInAlbum = photo(
            id = 302L,
            relativePath = "Pictures/精选相册/",
            sizeBytes = 2_400_000L,
            dateTakenMillis = 1_746_086_400_000L,
            displayName = "20250501旅行.jpg"
        ).copy(
            hasCameraExif = false,
            cameraModel = null,
            exifTagCount = 1
        )

        // 默认顺序中 EXIF_RICHNESS 排在 ALBUM 与 NAMING 之前，直接保留 Canon 原图
        val defaultDecision = PhotoDedupeEngine.evaluateKeepDecision(
            listOf(strippedCopyInAlbum, canonOriginal),
            RetentionPipelineConfig()
        )
        assertEquals(301L, defaultDecision.keepId)
        assertTrue(defaultDecision.reasonBadges.any { it.contains("Canon") })

        // 若用户把 ALBUM 调到 EXIF_RICHNESS 之前，则严格遵循用户顺序保留精选相册
        val albumFirst = RetentionPipelineConfig(
            rules = listOf(
                RetentionDimensionRule(RetentionDimensionType.ALBUM, true),
                RetentionDimensionRule(RetentionDimensionType.EXIF_RICHNESS, true),
                RetentionDimensionRule(RetentionDimensionType.LOCATION, true),
                RetentionDimensionRule(RetentionDimensionType.NAMING, true),
                RetentionDimensionRule(RetentionDimensionType.TIMESTAMP, true)
            )
        )
        assertEquals(
            302L,
            PhotoDedupeEngine.evaluateKeepDecision(listOf(strippedCopyInAlbum, canonOriginal), albumFirst).keepId
        )
    }

    @Test
    fun `trash audit engine flags EXIF degradation, lost location, and larger file deletion accurately`() {
        val keptWeakCopy = photo(
            id = 401L,
            relativePath = "Pictures/WeiXin/",
            sizeBytes = 1_800_000L,
            dateTakenMillis = 1_746_086_400_000L,
            displayName = "mmexport123.jpg"
        ).copy(
            hasLocation = false,
            hasCameraExif = false,
            exifTagCount = 1
        )

        val trashedStrongOriginalMeta = TrashBackupMetadata(
            hasLocation = true,
            hasCameraExif = true,
            cameraModel = "Canon EOS R5",
            exifTagCount = 12
        )

        val risks = TrashAuditEngine.evaluatePairRisks(
            trashedSizeBytes = 11_500_000L,
            trashedMeta = trashedStrongOriginalMeta,
            keptPhoto = keptWeakCopy
        )
        assertEquals(
            setOf(
                TrashRiskType.EXIF_DEGRADED,
                TrashRiskType.LOCATION_LOST,
                TrashRiskType.LARGER_FILE_DELETED
            ),
            risks
        )

        // 当相册保留的是信息更全、体积更大的原图时，应为 0 风险
        val keptStrongOriginal = keptWeakCopy.copy(
            sizeBytes = 11_500_000L,
            hasLocation = true,
            hasCameraExif = true,
            cameraModel = "Canon EOS R5",
            exifTagCount = 12
        )
        val noRisks = TrashAuditEngine.evaluatePairRisks(
            trashedSizeBytes = 1_800_000L,
            trashedMeta = TrashBackupMetadata(hasLocation = false, hasCameraExif = false, exifTagCount = 1),
            keptPhoto = keptStrongOriginal
        )
        assertTrue(noRisks.isEmpty())
    }

    @Test
    fun `prefers HEIF over JPEG when only format differs even though HEIF is smaller`() {
        val heifPhoto = photo(
            id = 501L,
            relativePath = "DCIM/Camera/",
            sizeBytes = 1_900_000L,
            dateTakenMillis = 1_746_086_400_000L,
            displayName = "IMG_20250501_120000.heic",
            width = 4032,
            height = 3024
        ).copy(mimeType = "image/heic", hasLocation = true, hasCameraExif = true, exifTagCount = 10)

        val jpegPhoto = photo(
            id = 502L,
            relativePath = "DCIM/Camera/",
            sizeBytes = 4_500_000L,
            dateTakenMillis = 1_746_086_400_000L,
            displayName = "IMG_20250501_120000.jpg",
            width = 4032,
            height = 3024
        ).copy(mimeType = "image/jpeg", hasLocation = true, hasCameraExif = true, exifTagCount = 10)

        val decision = PhotoDedupeEngine.evaluateKeepDecision(
            listOf(jpegPhoto, heifPhoto),
            RetentionPipelineConfig()
        )
        assertEquals(501L, decision.keepId)
        assertTrue(decision.reasonBadges.contains("HEIF格式优先"))

        // 回收站校验：同分辨率下删除 4.5MB JPEG、保留 1.9MB HEIF 不应误报删大留小
        val risks = TrashAuditEngine.evaluatePairRisks(
            trashedSizeBytes = jpegPhoto.sizeBytes,
            trashedMeta = TrashBackupMetadata(hasLocation = true, hasCameraExif = true, exifTagCount = 10),
            keptPhoto = heifPhoto,
            trashedDisplayName = jpegPhoto.displayName,
            trashedMimeType = jpegPhoto.mimeType,
            trashedWidth = jpegPhoto.width,
            trashedHeight = jpegPhoto.height
        )
        assertTrue(risks.isEmpty())
    }
}
