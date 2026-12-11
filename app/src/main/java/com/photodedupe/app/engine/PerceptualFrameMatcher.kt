package com.photodedupe.app.engine

import com.photodedupe.app.model.PhotoItem
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 归一化 48x48 YCbCr 采样网格（不依赖 Android Bitmap，便于纯 JVM 单元测试）。
 */
class PhotoFrameSample(
    val width: Int,
    val height: Int,
    val y: ByteArray,
    val cb: ByteArray,
    val cr: ByteArray
) {
    init {
        val expected = width * height
        require(width == GRID_SIZE && height == GRID_SIZE) {
            "Expected ${GRID_SIZE}x${GRID_SIZE} frame sample, got ${width}x${height}"
        }
        require(y.size == expected && cb.size == expected && cr.size == expected) {
            "Plane sizes must equal $expected"
        }
    }

    companion object {
        const val GRID_SIZE = 48
    }
}

/**
 * 紧凑的 256-bit（16x16 水平+垂直双梯度）感知指纹，用于 LSH 毫秒级召回候选同源图。
 */
data class VisualFingerprint(
    val bits0: Long,
    val bits1: Long,
    val bits2: Long,
    val bits3: Long,
    val meanY: Int,
    val meanCb: Int,
    val meanCr: Int
) {
    fun hammingDistance(other: VisualFingerprint): Int {
        return java.lang.Long.bitCount(bits0 xor other.bits0) +
            java.lang.Long.bitCount(bits1 xor other.bits1) +
            java.lang.Long.bitCount(bits2 xor other.bits2) +
            java.lang.Long.bitCount(bits3 xor other.bits3)
    }

    /**
     * 将 256-bit 切分为 16 段 16-bit 桶键（鸽巢原理：汉明距离 <= 15 时必然至少命中 1 个桶）。
     */
    fun bandKeys(): IntArray {
        val keys = IntArray(16)
        val words = longArrayOf(bits0, bits1, bits2, bits3)
        var idx = 0
        for (w in 0 until 4) {
            val word = words[w]
            for (s in 0 until 4) {
                val slice = ((word ushr (s * 16)) and 0xFFFFL).toInt()
                keys[idx] = (idx shl 16) or slice
                idx++
            }
        }
        return keys
    }
}

data class FrameMatchMetrics(
    val globalMae: Double,
    val luminanceNcc: Double,
    val top3PatchMae: Double,
    val maxPatchMae: Double
)

/**
 * 防连拍同源帧比对器：
 * - 第一关：宽高比严格门控（排除裁剪/构图不同的图）+ 相机亚秒连拍元数据门控。
 * - 第二关：256-bit 双梯度指纹 + 16 段 LSH 分桶快速初筛。
 * - 第三关：48x48 YCbCr 全局误差 + 归一化互相关（NCC）+ 8x8（64 块）局部块最大误差门控，
 *   精准放行“微信/社交压缩降分辨率图 vs 原图”，严格剔除眨眼/微动/手抖的连拍照片。
 */
object PerceptualFrameMatcher {

    const val MAX_HAMMING_DISTANCE = 18
    const val MAX_ASPECT_RATIO_DIFF = 0.015
    const val MAX_GLOBAL_MAE = 4.5
    const val MIN_LUMINANCE_NCC = 0.994
    const val MAX_TOP3_PATCH_MAE = 10.5
    const val MAX_SINGLE_PATCH_MAE = 14.0

    private const val PATCH_GRID = 8
    private const val PATCH_SIZE = PhotoFrameSample.GRID_SIZE / PATCH_GRID // 6

    fun computeFingerprint(sample: PhotoFrameSample): VisualFingerprint {
        // 将 48x48 均值池化到 16x16（每个单元 3x3 像素）
        val pooled = IntArray(16 * 16)
        for (gy in 0 until 16) {
            for (gx in 0 until 16) {
                var sum = 0
                val baseY = gy * 3
                val baseX = gx * 3
                for (dy in 0 until 3) {
                    val rowOffset = (baseY + dy) * 48 + baseX
                    for (dx in 0 until 3) {
                        sum += sample.y[rowOffset + dx].toInt() and 0xFF
                    }
                }
                pooled[gy * 16 + gx] = sum / 9
            }
        }

        val words = LongArray(4)
        var bitIndex = 0

        // 128-bit 水平梯度（16 行 × 8 跨步比较，覆盖整图水平结构）
        for (row in 0 until 16) {
            for (col in 0 until 8) {
                val left = pooled[row * 16 + col * 2]
                val right = pooled[row * 16 + col * 2 + 1]
                if (left >= right) {
                    words[bitIndex ushr 6] = words[bitIndex ushr 6] or (1L shl (bitIndex and 63))
                }
                bitIndex++
            }
        }

        // 128-bit 垂直梯度（8 跨步 × 16 列，覆盖整图垂直结构）
        for (row in 0 until 8) {
            for (col in 0 until 16) {
                val top = pooled[(row * 2) * 16 + col]
                val bottom = pooled[(row * 2 + 1) * 16 + col]
                if (top >= bottom) {
                    words[bitIndex ushr 6] = words[bitIndex ushr 6] or (1L shl (bitIndex and 63))
                }
                bitIndex++
            }
        }

        var sumY = 0L
        var sumCb = 0L
        var sumCr = 0L
        val count = sample.y.size
        for (i in 0 until count) {
            sumY += sample.y[i].toInt() and 0xFF
            sumCb += sample.cb[i].toInt() and 0xFF
            sumCr += sample.cr[i].toInt() and 0xFF
        }

        return VisualFingerprint(
            bits0 = words[0],
            bits1 = words[1],
            bits2 = words[2],
            bits3 = words[3],
            meanY = (sumY / count).toInt(),
            meanCb = (sumCb / count).toInt(),
            meanCr = (sumCr / count).toInt()
        )
    }

    fun isAspectRatioCompatible(a: PhotoItem, b: PhotoItem): Boolean {
        if (a.width <= 0 || a.height <= 0 || b.width <= 0 || b.height <= 0) return true
        val arA = a.width.toDouble() / a.height.toDouble()
        val arB = b.width.toDouble() / b.height.toDouble()
        val diff = abs(arA - arB) / max(arA, arB)
        return diff <= MAX_ASPECT_RATIO_DIFF
    }

    /**
     * 视频时长兼容门控：仅允许照片与照片、视频与视频比对；
     * 两个压缩/原版同源视频的时长差须在 1.5 秒或 2% 以内，避免不同视频误合并。
     */
    fun isMediaAndDurationCompatible(a: PhotoItem, b: PhotoItem): Boolean {
        if (a.mediaType != b.mediaType) return false
        if (!a.isVideo) return true
        if (a.durationMillis <= 0L || b.durationMillis <= 0L) return false
        val minDur = minOf(a.durationMillis, b.durationMillis)
        val tolerance = max(1_500L, (minDur * 0.02).toLong())
        return abs(a.durationMillis - b.durationMillis) <= tolerance
    }

    /**
     * 快速判定两张图是否明显属于同一相机的物理连拍（同分辨率 + 亚秒/数秒级不同快门时间）。
     */
    fun isLikelyCameraBurstPair(a: PhotoItem, b: PhotoItem): Boolean {
        val tA = a.exifDateTimeMillis ?: return false
        val tB = b.exifDateTimeMillis ?: return false
        if (!a.hasCameraExif || !b.hasCameraExif) return false
        if (a.width != b.width || a.height != b.height) return false
        val delta = abs(tA - tB)
        // 快门时间相差 50ms ~ 5s 且尺寸相同，极高概率是连拍而非同一帧复制
        return delta in 50L..5_000L
    }

    /**
     * 计算 48x48 YCbCr 网格全局误差、亮度归一化互相关及 64 个局部块的误差分布。
     */
    fun compareSamples(a: PhotoFrameSample, b: PhotoFrameSample): FrameMatchMetrics {
        val total = PhotoFrameSample.GRID_SIZE * PhotoFrameSample.GRID_SIZE
        var globalErrorSum = 0.0

        var sumA = 0.0
        var sumB = 0.0
        for (i in 0 until total) {
            val ya = (a.y[i].toInt() and 0xFF).toDouble()
            val yb = (b.y[i].toInt() and 0xFF).toDouble()
            val cba = (a.cb[i].toInt() and 0xFF).toDouble()
            val cbb = (b.cb[i].toInt() and 0xFF).toDouble()
            val cra = (a.cr[i].toInt() and 0xFF).toDouble()
            val crb = (b.cr[i].toInt() and 0xFF).toDouble()

            globalErrorSum += 0.65 * abs(ya - yb) + 0.175 * abs(cba - cbb) + 0.175 * abs(cra - crb)
            sumA += ya
            sumB += yb
        }

        val meanA = sumA / total
        val meanB = sumB / total
        var cov = 0.0
        var varA = 0.0
        var varB = 0.0
        for (i in 0 until total) {
            val da = (a.y[i].toInt() and 0xFF) - meanA
            val db = (b.y[i].toInt() and 0xFF) - meanB
            cov += da * db
            varA += da * da
            varB += db * db
        }

        val stdA = sqrt(varA / total)
        val stdB = sqrt(varB / total)
        val ncc = if (stdA < 2.0 && stdB < 2.0) {
            1.0
        } else if (varA <= 1e-6 || varB <= 1e-6) {
            0.0
        } else {
            (cov / sqrt(varA * varB)).coerceIn(-1.0, 1.0)
        }

        // 8x8 = 64 个局部 6x6 块分别计算误差，捕捉连拍中的局部微动或边缘位移
        val patchErrors = DoubleArray(PATCH_GRID * PATCH_GRID)
        var patchIdx = 0
        val pixelsPerPatch = (PATCH_SIZE * PATCH_SIZE).toDouble()
        for (py in 0 until PATCH_GRID) {
            for (px in 0 until PATCH_GRID) {
                var pSum = 0.0
                val startY = py * PATCH_SIZE
                val startX = px * PATCH_SIZE
                for (dy in 0 until PATCH_SIZE) {
                    val rowOffset = (startY + dy) * PhotoFrameSample.GRID_SIZE + startX
                    for (dx in 0 until PATCH_SIZE) {
                        val idx = rowOffset + dx
                        val ya = a.y[idx].toInt() and 0xFF
                        val yb = b.y[idx].toInt() and 0xFF
                        val cba = a.cb[idx].toInt() and 0xFF
                        val cbb = b.cb[idx].toInt() and 0xFF
                        val cra = a.cr[idx].toInt() and 0xFF
                        val crb = b.cr[idx].toInt() and 0xFF
                        pSum += 0.65 * abs(ya - yb) + 0.175 * abs(cba - cbb) + 0.175 * abs(cra - crb)
                    }
                }
                patchErrors[patchIdx++] = pSum / pixelsPerPatch
            }
        }

        patchErrors.sortDescending()
        val maxPatch = patchErrors[0]
        val top3 = (patchErrors[0] + patchErrors[1] + patchErrors[2]) / 3.0

        return FrameMatchMetrics(
            globalMae = globalErrorSum / total,
            luminanceNcc = ncc,
            top3PatchMae = top3,
            maxPatchMae = maxPatch
        )
    }

    fun isSameFrameMatch(metrics: FrameMatchMetrics): Boolean {
        return metrics.globalMae <= MAX_GLOBAL_MAE &&
            metrics.luminanceNcc >= MIN_LUMINANCE_NCC &&
            metrics.top3PatchMae <= MAX_TOP3_PATCH_MAE &&
            metrics.maxPatchMae <= MAX_SINGLE_PATCH_MAE
    }

    /**
     * 从 ARGB IntArray（48x48）快速构造 YCbCr PhotoFrameSample。
     */
    fun fromArgbPixels(pixels: IntArray): PhotoFrameSample {
        val total = PhotoFrameSample.GRID_SIZE * PhotoFrameSample.GRID_SIZE
        require(pixels.size == total) { "Expected $total ARGB pixels, got ${pixels.size}" }
        val yArr = ByteArray(total)
        val cbArr = ByteArray(total)
        val crArr = ByteArray(total)
        for (i in 0 until total) {
            val c = pixels[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val y = ((0.299 * r + 0.587 * g + 0.114 * b).toInt()).coerceIn(0, 255)
            val cb = ((128.0 - 0.168736 * r - 0.331264 * g + 0.5 * b).toInt()).coerceIn(0, 255)
            val cr = ((128.0 + 0.5 * r - 0.418688 * g - 0.081312 * b).toInt()).coerceIn(0, 255)
            yArr[i] = y.toByte()
            cbArr[i] = cb.toByte()
            crArr[i] = cr.toByte()
        }
        return PhotoFrameSample(
            width = PhotoFrameSample.GRID_SIZE,
            height = PhotoFrameSample.GRID_SIZE,
            y = yArr,
            cb = cbArr,
            cr = crArr
        )
    }
}
