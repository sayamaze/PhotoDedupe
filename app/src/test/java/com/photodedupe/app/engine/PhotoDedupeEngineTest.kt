package com.photodedupe.app.engine

import com.photodedupe.app.model.ClusterRetentionRule
import com.photodedupe.app.model.KeepStrategy
import com.photodedupe.app.model.PhotoItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.MessageDigest

class PhotoDedupeEngineTest {

    private class InMemoryStreamProvider(
        private val bytesByUri: Map<String, ByteArray?>,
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
    }

    private fun photo(
        id: Long,
        relativePath: String,
        sizeBytes: Long,
        dateTakenMillis: Long
    ): PhotoItem = PhotoItem(
        id = id,
        contentUri = "content://media/external/images/media/$id",
        displayName = "IMG_$id.jpg",
        relativePath = relativePath,
        bucketName = relativePath.substringAfterLast('/', "相册"),
        sizeBytes = sizeBytes,
        width = 4000,
        height = 3000,
        dateTakenMillis = dateTakenMillis,
        dateModifiedSeconds = dateTakenMillis / 1000L,
        mimeType = "image/jpeg"
    )

    @Test
    fun `finds exact duplicates and ignores same-size different-content photos`() = runTest {
        val dupBytes = ByteArray(200_000) { (it % 251).toByte() }
        val sameSizeMiddleDiff = dupBytes.copyOf().apply {
            // 首尾 64KB 完全相同，仅修改中间字节，验证不会因边缘指纹误判
            this[100_000] = (this[100_000].toInt() xor 0xFF).toByte()
        }
        val uniqueBytes = ByteArray(150_000) { 7 }

        val photos = listOf(
            photo(1L, "Pictures/WeiXin/", dupBytes.size.toLong(), 2000L),
            photo(2L, "DCIM/Camera/", dupBytes.size.toLong(), 1000L),
            photo(3L, "Download/", sameSizeMiddleDiff.size.toLong(), 3000L),
            photo(4L, "DCIM/Camera/", uniqueBytes.size.toLong(), 4000L)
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

        val groups = engine.findExactDuplicates(photos, KeepStrategy.CAMERA_FIRST)

        assertEquals(1, groups.size)
        val group = groups.first()
        // 非相机整理目录 Pictures/WeiXin/ 优先于 DCIM/Camera/
        assertEquals(listOf(1L, 2L), group.items.map { it.id })
        assertEquals(1L, group.recommendedKeepId)
        assertEquals(dupBytes.size.toLong(), group.reclaimableBytes)
    }

    @Test
    fun `respects EARLIEST and LATEST keep strategies`() = runTest {
        val bytes = ByteArray(1024) { 42 }
        val photos = listOf(
            photo(10L, "DCIM/Camera/", 1024L, 5000L),
            photo(11L, "Pictures/WeChat/", 1024L, 1000L),
            photo(12L, "Download/", 1024L, 9000L)
        )
        val provider = InMemoryStreamProvider(
            photos.associate { it.contentUri to bytes.copyOf() }
        )
        val engine = PhotoDedupeEngine(provider)

        val earliestGroups = engine.findExactDuplicates(photos, KeepStrategy.EARLIEST)
        assertEquals(11L, earliestGroups.single().recommendedKeepId)

        val latestGroups = engine.findExactDuplicates(photos, KeepStrategy.LATEST)
        assertEquals(12L, latestGroups.single().recommendedKeepId)
    }

    @Test
    fun `prioritizes location then non-camera album then original filename`() {
        val cameraWithLocation = photo(1L, "DCIM/Camera/", 2048L, 5000L).copy(
            displayName = "IMG_20261124_162623 (1).jpg",
            hasLocation = true,
            latitude = 31.2304,
            longitude = 121.4737
        )
        val albumNoLocation = photo(2L, "Pictures/旅行相册/", 2048L, 1000L).copy(
            displayName = "IMG_20261124_162623.jpg",
            hasLocation = false
        )

        // 1. 有地点信息永远是绝对第一优先级（即使在 Camera 目录且带副本后缀）
        assertEquals(
            1L,
            PhotoDedupeEngine.pickRecommendedKeepId(
                listOf(albumNoLocation, cameraWithLocation),
                KeepStrategy.CAMERA_FIRST
            )
        )

        // 2. 均有/均无地点信息时，非相机目录（已整理相册）优先于 DCIM/Camera
        val cameraNoLocation = photo(3L, "DCIM/Camera/", 2048L, 500L).copy(
            displayName = "IMG_20261124_162623.jpg"
        )
        assertEquals(
            2L,
            PhotoDedupeEngine.pickRecommendedKeepId(
                listOf(cameraNoLocation, albumNoLocation),
                KeepStrategy.CAMERA_FIRST
            )
        )

        // 3. 同为整理相册且地点一致时，原文件名优先于带序号后缀的附件名
        val albumCopyParen = photo(4L, "Pictures/旅行相册/", 2048L, 500L).copy(
            displayName = "IMG_20261124_162623 (1).jpg"
        )
        val albumCopyUnderscore = photo(5L, "Pictures/旅行相册/", 2048L, 400L).copy(
            displayName = "IMG_20261124_162623_1.jpg"
        )
        assertEquals(
            2L,
            PhotoDedupeEngine.pickRecommendedKeepId(
                listOf(albumCopyParen, albumCopyUnderscore, albumNoLocation),
                KeepStrategy.CAMERA_FIRST
            )
        )
    }

    @Test
    fun `cluster retention rule supports custom folder preference and location override`() {
        val cameraPhoto = photo(1L, "DCIM/Camera/", 2048L, 1000L).copy(
            displayName = "IMG_20261124_162623.jpg",
            hasLocation = false
        )
        val wechatPhoto = photo(2L, "Pictures/WeiXin/", 2048L, 2000L).copy(
            displayName = "wx_123.jpg",
            hasLocation = false
        )

        // 用户自定义保留 DCIM/Camera 时，优先保留相机目录（即使默认智能策略会保留非相机目录）
        assertEquals(
            1L,
            PhotoDedupeEngine.pickKeepIdByClusterRule(
                items = listOf(cameraPhoto, wechatPhoto),
                rule = ClusterRetentionRule.PreferFolder("DCIM/Camera"),
                alwaysPreferLocation = true
            )
        )

        // 若微信副本有地点信息且开启“始终优先地点”，则地点优先；关闭时则严格按指定目录保留
        val wechatWithLocation = wechatPhoto.copy(hasLocation = true, latitude = 31.2, longitude = 121.4)
        assertEquals(
            2L,
            PhotoDedupeEngine.pickKeepIdByClusterRule(
                items = listOf(cameraPhoto, wechatWithLocation),
                rule = ClusterRetentionRule.PreferFolder("DCIM/Camera"),
                alwaysPreferLocation = true
            )
        )
        assertEquals(
            1L,
            PhotoDedupeEngine.pickKeepIdByClusterRule(
                items = listOf(cameraPhoto, wechatWithLocation),
                rule = ClusterRetentionRule.PreferFolder("DCIM/Camera"),
                alwaysPreferLocation = false
            )
        )
    }

    @Test
    fun `skips unreadable streams gracefully`() = runTest {
        val bytes = ByteArray(512) { 9 }
        val photos = listOf(
            photo(1L, "DCIM/Camera/", 512L, 1000L),
            photo(2L, "Download/", 512L, 2000L)
        )
        val provider = InMemoryStreamProvider(
            mapOf(
                photos[0].contentUri to bytes,
                photos[1].contentUri to null
            )
        )
        val engine = PhotoDedupeEngine(provider)

        val groups = engine.findExactDuplicates(photos, KeepStrategy.CAMERA_FIRST)
        assertTrue(groups.isEmpty())
    }
}
