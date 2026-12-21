package edu.swun.aci.campus.ecard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EcardCardFaceTest {
    @Test
    fun parsePresetAndFallback() {
        assertEquals(
            EcardCardFaceSelection.Preset(EcardFacePreset.CLASSIC_RED),
            EcardCardFaceSelection.parse(null),
        )
        assertEquals(
            EcardCardFaceSelection.Preset(EcardFacePreset.CLASSIC_RED),
            EcardCardFaceSelection.parse(""),
        )
        assertEquals(
            EcardCardFaceSelection.Preset(EcardFacePreset.AMBER_GOLD),
            EcardCardFaceSelection.parse("preset:amber_gold"),
        )
        assertEquals(
            EcardCardFaceSelection.Preset(EcardFacePreset.CLASSIC_RED),
            EcardCardFaceSelection.parse("preset:unknown_id"),
        )
        assertEquals(
            EcardCardFaceSelection.Preset(EcardFacePreset.CLASSIC_RED),
            EcardCardFaceSelection.parse("garbage"),
        )
    }

    @Test
    fun parseCustomAndRejectTraversal() {
        val valid = EcardCardFaceSelection.parse("custom:face_123.jpg")
        assertEquals(EcardCardFaceSelection.Custom("face_123.jpg"), valid)
        assertEquals("custom:face_123.jpg", valid.toPrefValue())

        assertFalse(EcardCardFaceSelection.isSafeFilename("../secret.jpg"))
        assertFalse(EcardCardFaceSelection.isSafeFilename("a/b.jpg"))
        assertFalse(EcardCardFaceSelection.isSafeFilename("a\\b.jpg"))
        assertTrue(EcardCardFaceSelection.isSafeFilename("face_1700000000.jpg"))

        assertEquals(
            EcardCardFaceSelection.DEFAULT,
            EcardCardFaceSelection.parse("custom:../escape.jpg"),
        )
    }

    @Test
    fun computeCropRectPortraitSource() {
        val rect = computeCropRect(srcWidth = 1000, srcHeight = 2000, scale = 1f)
        assertEquals(0, rect.left)
        assertEquals(1000, rect.right)
        val expectedHeight = (1000f / ECARD_CARD_ASPECT).toInt()
        assertTrue(kotlin.math.abs(rect.height - expectedHeight) <= 1)
        assertTrue(rect.top > 0 && rect.bottom < 2000)
    }

    @Test
    fun computeCropRectLandscapeSourceAndPanClamp() {
        val rectCenter = computeCropRect(srcWidth = 3000, srcHeight = 969, scale = 1f)
        assertEquals(0, rectCenter.top)
        assertEquals(969, rectCenter.bottom)
        assertTrue(kotlin.math.abs(rectCenter.width - 1536) <= 1)

        val rectFarLeft = computeCropRect(
            srcWidth = 3000,
            srcHeight = 969,
            scale = 1f,
            offsetXFraction = 10f,
        )
        assertEquals(0, rectFarLeft.left)
        assertEquals(rectCenter.width, rectFarLeft.width)

        val rectFarRight = computeCropRect(
            srcWidth = 3000,
            srcHeight = 969,
            scale = 1f,
            offsetXFraction = -10f,
        )
        assertEquals(3000, rectFarRight.right)
        assertEquals(rectCenter.width, rectFarRight.width)
    }

    @Test
    fun computeCropRectZoomShrinksWindow() {
        val base = computeCropRect(srcWidth = 1536, srcHeight = 969, scale = 1f)
        val zoomed = computeCropRect(srcWidth = 1536, srcHeight = 969, scale = 2f)
        assertEquals(1536, base.width)
        assertEquals(969, base.height)
        assertTrue(kotlin.math.abs(zoomed.width - 768) <= 1)
        assertTrue(kotlin.math.abs(zoomed.height - 485) <= 1)
    }

    @Test
    fun computeMaxCropOffsetFractionPortraitAt1xCanPanVertically() {
        val (maxX, maxY) = computeMaxCropOffsetFraction(srcWidth = 1000, srcHeight = 2000, scale = 1f)
        assertEquals(0f, maxX, 1e-5f)
        assertTrue(maxY > 0.5f)

        val topEdge = computeCropRect(srcWidth = 1000, srcHeight = 2000, scale = 1f, offsetYFraction = maxY)
        val bottomEdge = computeCropRect(srcWidth = 1000, srcHeight = 2000, scale = 1f, offsetYFraction = -maxY)
        assertEquals(0, topEdge.top)
        assertEquals(2000, bottomEdge.bottom)
        assertEquals(0, topEdge.left)
        assertEquals(1000, topEdge.right)
    }

    @Test
    fun computeMaxCropOffsetFractionUltraWideAt1xCanPanHorizontally() {
        val (maxX, maxY) = computeMaxCropOffsetFraction(srcWidth = 3000, srcHeight = 1000, scale = 1f)
        assertTrue(maxX > 0.2f)
        assertEquals(0f, maxY, 1e-5f)

        val leftEdge = computeCropRect(srcWidth = 3000, srcHeight = 1000, scale = 1f, offsetXFraction = maxX)
        val rightEdge = computeCropRect(srcWidth = 3000, srcHeight = 1000, scale = 1f, offsetXFraction = -maxX)
        assertEquals(0, leftEdge.left)
        assertEquals(3000, rightEdge.right)
        assertEquals(0, leftEdge.top)
        assertEquals(1000, leftEdge.bottom)
    }

    @Test
    fun computeMaxCropOffsetFractionZoomedMatchesCropRectEdges() {
        val (maxX, maxY) = computeMaxCropOffsetFraction(srcWidth = 1000, srcHeight = 2000, scale = 2.5f)
        assertTrue(maxX > 0f && maxY > 0f)

        val topLeft = computeCropRect(
            srcWidth = 1000,
            srcHeight = 2000,
            scale = 2.5f,
            offsetXFraction = maxX,
            offsetYFraction = maxY,
        )
        val bottomRight = computeCropRect(
            srcWidth = 1000,
            srcHeight = 2000,
            scale = 2.5f,
            offsetXFraction = -maxX,
            offsetYFraction = -maxY,
        )
        assertEquals(0, topLeft.left)
        assertEquals(0, topLeft.top)
        assertEquals(1000, bottomRight.right)
        assertEquals(2000, bottomRight.bottom)
    }

    @Test
    fun appendCustomFaceFilenameEvictsOldest() {
        val existing = (1..10).map { "face_$it.jpg" }
        val (kept, evicted) = appendCustomFaceFilename(existing, "face_11.jpg", maxCount = 10)
        assertEquals(10, kept.size)
        assertEquals("face_11.jpg", kept.first())
        assertEquals(listOf("face_10.jpg"), evicted)
    }
}
