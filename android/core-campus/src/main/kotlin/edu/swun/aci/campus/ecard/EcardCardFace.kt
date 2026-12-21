package edu.swun.aci.campus.ecard

import kotlin.math.roundToInt

/** 一卡通卡面标准像素与比例（1536 × 969）。 */
const val ECARD_TARGET_WIDTH: Int = 1536
const val ECARD_TARGET_HEIGHT: Int = 969
const val ECARD_CARD_ASPECT: Float = ECARD_TARGET_WIDTH.toFloat() / ECARD_TARGET_HEIGHT.toFloat()

/** 最多保留的自定义卡面数量。 */
const val ECARD_MAX_CUSTOM_FACES: Int = 10

/** 精选预设卡面枚举。 */
enum class EcardFacePreset(
    val id: String,
    val title: String,
    val subtitle: String,
) {
    CLASSIC_RED(
        id = "classic_red",
        title = "经典民大红",
        subtitle = "品牌红渐变与几何圆环",
    ),
    AMBER_GOLD(
        id = "amber_gold",
        title = "暖金晨光",
        subtitle = "柔和琥珀与斜切光纹",
    ),
    CELADON_GREEN(
        id = "celadon_green",
        title = "青瓷微风",
        subtitle = "清新青绿与水波弧线",
    ),
    DUSK_BLUE(
        id = "dusk_blue",
        title = "暮蓝静夜",
        subtitle = "沉稳蓝调与星轨轮廓",
    ),
    INK_MINIMAL(
        id = "ink_minimal",
        title = "墨韵极简",
        subtitle = "哑光深灰与极简构图",
    );

    companion object {
        fun fromId(id: String?): EcardFacePreset? {
            if (id.isNullOrBlank()) return null
            return entries.firstOrNull { it.id == id }
        }
    }
}

/** 当前选中的卡面规格：预设或本机自定义图片文件名。 */
sealed interface EcardCardFaceSelection {
    data class Preset(val preset: EcardFacePreset) : EcardCardFaceSelection
    data class Custom(val filename: String) : EcardCardFaceSelection

    fun toPrefValue(): String = when (this) {
        is Preset -> "$PRESET_PREFIX${preset.id}"
        is Custom -> "$CUSTOM_PREFIX$filename"
    }

    companion object {
        const val PRESET_PREFIX: String = "preset:"
        const val CUSTOM_PREFIX: String = "custom:"
        val DEFAULT: EcardCardFaceSelection = Preset(EcardFacePreset.CLASSIC_RED)

        /** 解析偏好字符串，未知或非法格式一律安全回退默认「经典民大红」。 */
        fun parse(raw: String?): EcardCardFaceSelection {
            if (raw.isNullOrBlank()) return DEFAULT
            return when {
                raw.startsWith(PRESET_PREFIX) -> {
                    val id = raw.removePrefix(PRESET_PREFIX).trim()
                    val preset = EcardFacePreset.fromId(id) ?: return DEFAULT
                    Preset(preset)
                }
                raw.startsWith(CUSTOM_PREFIX) -> {
                    val filename = raw.removePrefix(CUSTOM_PREFIX).trim()
                    if (isSafeFilename(filename)) Custom(filename) else DEFAULT
                }
                else -> DEFAULT
            }
        }

        /** 防止路径穿越：仅允许不含分隔符的纯文件名。 */
        fun isSafeFilename(name: String): Boolean {
            if (name.isBlank()) return false
            if (name.contains('/') || name.contains('\\') || name.contains("..")) return false
            return true
        }
    }
}

/** 裁切矩形（源图坐标系，单位像素，右/下边界不含）。 */
data class EcardCropRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** 计算刚好填满目标比例时的基础裁切窗口（scale = 1f）。 */
private fun computeBaseCropSize(
    srcWidth: Int,
    srcHeight: Int,
    targetAspect: Float,
): Pair<Float, Float> {
    val srcAspect = srcWidth.toFloat() / srcHeight.toFloat()
    return if (srcAspect >= targetAspect) {
        val baseH = srcHeight.toFloat()
        (baseH * targetAspect) to baseH
    } else {
        val baseW = srcWidth.toFloat()
        baseW to (baseW / targetAspect)
    }
}

/**
 * 纯计算函数：计算在给定缩放倍率 [scale] 下，相对于取景框尺寸（`cropW` / `cropH`）的
 * 最大允许归一化平移比例 `(maxOffsetXFraction, maxOffsetYFraction)`。
 *
 * 与 [computeCropRect] 共用同一套 `baseW` / `baseH` 与 `cropW` / `cropH` 推导，
 * 保证 UI 拖动钳制与实际裁切严格对齐、零黑边。
 */
fun computeMaxCropOffsetFraction(
    srcWidth: Int,
    srcHeight: Int,
    scale: Float = 1f,
    targetAspect: Float = ECARD_CARD_ASPECT,
): Pair<Float, Float> {
    require(srcWidth > 0 && srcHeight > 0) { "Source dimensions must be positive" }
    require(targetAspect > 0f) { "Target aspect must be positive" }

    val safeScale = scale.coerceIn(1f, 5f)
    val (baseW, baseH) = computeBaseCropSize(srcWidth, srcHeight, targetAspect)
    val cropW = (baseW / safeScale).coerceIn(1f, srcWidth.toFloat())
    val cropH = (baseH / safeScale).coerceIn(1f, srcHeight.toFloat())

    val maxOffsetXFraction = ((srcWidth - cropW) / (2f * cropW)).coerceAtLeast(0f)
    val maxOffsetYFraction = ((srcHeight - cropH) / (2f * cropH)).coerceAtLeast(0f)
    return maxOffsetXFraction to maxOffsetYFraction
}

/**
 * 纯计算函数：根据源图宽高、缩放倍率与归一化平移偏移，算出目标比例的源图裁切矩形。
 *
 * - [scale] 被钳制在 `[1f, 5f]` 之间（1f = 刚好填满目标框，无黑边）。
 * - [offsetXFraction] / [offsetYFraction] 表示用户拖动偏移相对于「当前可视框尺寸」的归一化比例：
 *   正值代表内容向右/向下拖动（即取景窗口向左/向上移动）。
 * - 输出严格钳制在 `[0, srcWidth] × [0, srcHeight]` 内。
 */
fun computeCropRect(
    srcWidth: Int,
    srcHeight: Int,
    scale: Float = 1f,
    offsetXFraction: Float = 0f,
    offsetYFraction: Float = 0f,
    targetAspect: Float = ECARD_CARD_ASPECT,
): EcardCropRect {
    require(srcWidth > 0 && srcHeight > 0) { "Source dimensions must be positive" }
    require(targetAspect > 0f) { "Target aspect must be positive" }

    val safeScale = scale.coerceIn(1f, 5f)
    val (baseW, baseH) = computeBaseCropSize(srcWidth, srcHeight, targetAspect)

    val cropW = (baseW / safeScale).coerceIn(1f, srcWidth.toFloat())
    val cropH = (baseH / safeScale).coerceIn(1f, srcHeight.toFloat())

    val centerX = srcWidth / 2f - offsetXFraction * cropW
    val centerY = srcHeight / 2f - offsetYFraction * cropH

    val maxLeft = (srcWidth - cropW).coerceAtLeast(0f)
    val maxTop = (srcHeight - cropH).coerceAtLeast(0f)

    val leftF = (centerX - cropW / 2f).coerceIn(0f, maxLeft)
    val topF = (centerY - cropH / 2f).coerceIn(0f, maxTop)

    val left = leftF.roundToInt().coerceIn(0, srcWidth - 1)
    val top = topF.roundToInt().coerceIn(0, srcHeight - 1)
    val right = (leftF + cropW).roundToInt().coerceIn(left + 1, srcWidth)
    val bottom = (topF + cropH).roundToInt().coerceIn(top + 1, srcHeight)

    return EcardCropRect(left = left, top = top, right = right, bottom = bottom)
}

/**
 * 往自定义列表头部插入新文件名，并裁剪到 [maxCount] 张，返回 `(保留列表, 需淘汰列表)`。
 */
fun appendCustomFaceFilename(
    existing: List<String>,
    newFilename: String,
    maxCount: Int = ECARD_MAX_CUSTOM_FACES,
): Pair<List<String>, List<String>> {
    val updated = listOf(newFilename) + existing.filter { it != newFilename }
    if (updated.size <= maxCount) return updated to emptyList()
    return updated.take(maxCount) to updated.drop(maxCount)
}
