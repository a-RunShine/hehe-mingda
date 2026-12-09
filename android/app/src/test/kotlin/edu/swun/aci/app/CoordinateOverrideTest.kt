package edu.swun.aci.app

import edu.swun.aci.app.data.SignerConfigDto
import edu.swun.aci.app.ui.CoordinateOverrideLogic
import edu.swun.aci.app.ui.CoordinateOverrideLogic.CoordinateValidation
import edu.swun.aci.app.ui.ValidationOutcome
import edu.swun.aci.signer.BuildingRegistry
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.LocationBinding
import edu.swun.aci.signer.LocationBindingKind
import edu.swun.aci.signer.RoomVerdictSource
import edu.swun.aci.signer.SignCoordinates
import edu.swun.aci.signer.SignerConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #345 手动输入坐标覆盖（含内置楼栋）回归与优先级守卫测试。
 */
class CoordinateOverrideTest {

    @Test
    fun `built-in building override applies to whole building and restore reverts to default`() {
        val base = SignerConfig()
        val outcome = CoordinateOverrideLogic.saveCoordinateOverride(
            config = base,
            target = "博闻楼",
            latitude = 30.5671234,
            longitude = 103.9725678,
        )
        assertTrue(outcome is ValidationOutcome.Valid)
        val updated = (outcome as ValidationOutcome.Valid).value
        assertEquals(1, updated.manualBindings.size)
        val saved = updated.manualBindings.single()
        assertEquals(LocationBindingKind.BUILDING, saved.kind)
        assertEquals("博闻楼", saved.key)
        assertEquals(30, saved.accuracy)

        val verdict = updated.roomRegistry().verdict("BW-201", allowFallback = false)
        assertEquals(RoomVerdictSource.BUILT_IN_OVERRIDE, verdict.source)
        assertEquals(30.5671234, verdict.coords!!.latitude, 1e-7)
        assertEquals(103.9725678, verdict.coords!!.longitude, 1e-7)

        val restored = CoordinateOverrideLogic.deleteCoordinateOverrideOrBinding(updated, "博闻楼")
        assertTrue(restored.manualBindings.isEmpty())
        val defaultVerdict = restored.roomRegistry().verdict("BW-201", allowFallback = false)
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, defaultVerdict.source)
        val builtIn = BuildingRegistry.match("BW-201")!!
        assertEquals(builtIn.submitLatitude, defaultVerdict.coords!!.latitude, 1e-7)
    }

    @Test
    fun `priority guard - BUILDING override beats default and non-builtin bindings never override built-in`() {
        val cfg = SignerConfig(
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.PREFIX,
                    key = "BW",
                    buildingName = "假楼",
                    latitude = 30.1,
                    longitude = 103.1,
                ),
                LocationBinding(
                    kind = LocationBindingKind.BUILDING,
                    key = "博闻楼",
                    buildingName = "博闻楼",
                    latitude = 30.5679,
                    longitude = 103.9729,
                ),
            ),
        )
        val verdict = cfg.roomRegistry().verdict("BW-105", allowFallback = false)
        assertEquals(RoomVerdictSource.BUILT_IN_OVERRIDE, verdict.source)
        assertEquals(30.5679, verdict.coords!!.latitude, 1e-7)

        // 删除 BUILDING 后仍应回到内置默认点，而不是被 PREFIX:BW 接管
        val afterDelete = CoordinateOverrideLogic.deleteCoordinateOverrideOrBinding(cfg, "博闻楼")
        val fallbackVerdict = afterDelete.roomRegistry().verdict("BW-105", allowFallback = false)
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, fallbackVerdict.source)
    }

    @Test
    fun `unmatched and manual-bound non-builtin locations save as PREFIX or EXACT_NAME and delete back to unmatched`() {
        val base = SignerConfig()
        val created = (
            CoordinateOverrideLogic.saveCoordinateOverride(
                config = base,
                target = "TY-101",
                latitude = 30.5664,
                longitude = 103.9638,
            ) as ValidationOutcome.Valid
            ).value
        val binding = created.manualBindings.single()
        assertEquals(LocationBindingKind.PREFIX, binding.kind)
        assertEquals("TY", binding.key)
        assertEquals(RoomVerdictSource.MANUAL_BINDING, created.roomRegistry().verdict("TY-202", false).source)

        val edited = (
            CoordinateOverrideLogic.saveCoordinateOverride(
                config = created,
                target = "TY-202",
                latitude = 30.5665,
                longitude = 103.9639,
            ) as ValidationOutcome.Valid
            ).value
        assertEquals(1, edited.manualBindings.size)
        assertEquals(30.5665, edited.roomRegistry().verdict("TY-101", false).coords!!.latitude, 1e-7)

        val deleted = CoordinateOverrideLogic.deleteCoordinateOverrideOrBinding(edited, "TY-101")
        assertEquals(RoomVerdictSource.UNMATCHED, deleted.roomRegistry().verdict("TY-101", false).source)
    }

    @Test
    fun `input validation handles empty, non-numeric, out-of-range, same-point, and 500m warning`() {
        val current = SignCoordinates(30.566380, 103.971966, 30)
        assertTrue(CoordinateOverrideLogic.validateCoordinateInput("", "103.9", current) is CoordinateValidation.Invalid)
        assertTrue(CoordinateOverrideLogic.validateCoordinateInput("abc", "103.9", current) is CoordinateValidation.Invalid)
        assertTrue(CoordinateOverrideLogic.validateCoordinateInput("91.0", "103.9", current) is CoordinateValidation.Invalid)
        assertTrue(CoordinateOverrideLogic.validateCoordinateInput("30.5", "181.0", current) is CoordinateValidation.Invalid)
        assertTrue(
            CoordinateOverrideLogic.validateCoordinateInput("30.566380", "103.971966", current)
                is CoordinateValidation.Invalid,
        )

        val far = CoordinateOverrideLogic.validateCoordinateInput("30.575000", "103.971966", current)
        assertTrue(far is CoordinateValidation.Valid)
        assertTrue((far as CoordinateValidation.Valid).requiresFarConfirmation)

        val near = CoordinateOverrideLogic.validateCoordinateInput("30.566500", "103.972000", current)
        assertTrue(near is CoordinateValidation.Valid)
        assertFalse((near as CoordinateValidation.Valid).requiresFarConfirmation)

        assertEquals("30.566380" to "103.971966", CoordinateOverrideLogic.parseLatLonPair("30.566380， 103.971966"))
        assertNull(CoordinateOverrideLogic.parseLatLonPair("30.566380"))
    }

    @Test
    fun `config round-trip preserves BUILDING override`() {
        val cfg = SignerConfig(
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.BUILDING,
                    key = "群言堂",
                    buildingName = "群言堂",
                    latitude = 30.5651,
                    longitude = 103.9695,
                    accuracy = 30,
                    verified = true,
                ),
            ),
        )
        val json = Json.encodeToString(SignerConfigDto.from(cfg))
        val decoded = Json.decodeFromString<SignerConfigDto>(json).toDomain()
        assertEquals(1, decoded.manualBindings.size)
        val b = decoded.manualBindings.single()
        assertEquals(LocationBindingKind.BUILDING, b.kind)
        assertEquals("群言堂", b.key)
        assertTrue(b.verified)
        assertNotNull(decoded.roomRegistry().verdict("群言堂", false).coords)
    }

    @Test
    fun `guard - map prefill uses user override then built-in submit point, never raw buildings js`() {
        val rawMapPoint = CampusMap.points.first { it.name == "博学楼" }
        val rawCoords = CampusMap.coordsOf(rawMapPoint)
        val builtIn = BuildingRegistry.match("博学楼")!!
        assertTrue(
            "前置条件：博学楼的 buildings.js 原始点应明显偏离内置默认提交点",
            CampusMap.distanceMeters(
                rawCoords.latitude,
                rawCoords.longitude,
                builtIn.submitLatitude,
                builtIn.submitLongitude,
            ) > 200.0,
        )

        val defaultPrefill = CoordinateOverrideLogic.resolveMapBuildingPrefill(SignerConfig(), "博学楼")
        assertNotNull(defaultPrefill)
        assertEquals(builtIn.submitLatitude, defaultPrefill!!.latitude, 1e-7)
        assertEquals(builtIn.submitLongitude, defaultPrefill.longitude, 1e-7)

        val withOverride = SignerConfig(
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.BUILDING,
                    key = "博学楼",
                    buildingName = "博学楼",
                    latitude = 30.5675,
                    longitude = 103.9725,
                ),
            ),
        )
        val overridePrefill = CoordinateOverrideLogic.resolveMapBuildingPrefill(withOverride, "博学楼")
        assertNotNull(overridePrefill)
        assertEquals(30.5675, overridePrefill!!.latitude, 1e-7)
        assertEquals(103.9725, overridePrefill.longitude, 1e-7)

        assertNull(CoordinateOverrideLogic.resolveMapBuildingPrefill(SignerConfig(), "未匹配新场馆"))
    }
}
