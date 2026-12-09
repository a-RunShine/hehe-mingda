package edu.swun.aci.signer

/**
 * 位置判定黄金夹具的唯一来源（#204 矩阵与 #209 重放共用）。
 *
 * 两份测试此前各抄了一份 15 栋代表名与 7 处手选点位。任何一处改动只改一边，
 * 两个黄金测试就会悄悄漂移。夹具收到这里之后，改点位只有一处。
 *
 * 两处唯一有意保留的差异是 `LocationBinding.buildingName`：
 * - 矩阵把原名写进 `buildingName`，用来验证界面能展示楼名；
 * - 重放写空串，对齐旧 [RoomDecision.Matched] 不携带楼名的口径。
 * 因此 [manualBindings] 用参数表达这个差异，不强行统一。
 */
internal object VerdictFixture {

    /** 内置 15 栋/场馆各取一个代表性教室名；明德楼用有实签证据的 M-222。 */
    fun sampleFor(building: Building): String = when {
        building.prefix.isEmpty() -> building.name
        building.prefix == "M" -> "M-222"
        else -> building.prefix + "-101"
    }

    /** 7 处刻意保留手选的点位（无手动规则时保持未匹配）。 */
    val manualPoints: List<Pair<String, SignCoordinates>> = listOf(
        "博才楼" to SignCoordinates(30.5691, 103.9615),
        "建筑学院" to SignCoordinates(30.5692, 103.9616),
        "体育馆" to SignCoordinates(30.5693, 103.9617),
        "室内运动中心" to SignCoordinates(30.5694, 103.9618),
        "南区看台西" to SignCoordinates(30.5695, 103.9619),
        "北区看台" to SignCoordinates(30.5696, 103.9620),
        "风雨球场" to SignCoordinates(30.5697, 103.9621),
    )

    /**
     * 把 [manualPoints] 变成手动绑定规则。
     *
     * @param buildingNameFor 每个点位写进 `LocationBinding.buildingName` 的取值。
     *   默认空串（重放口径）；矩阵传 `{ it }` 以保留楼名（展示口径）。
     */
    fun manualBindings(buildingNameFor: (String) -> String = { "" }): List<LocationBinding> =
        manualPoints.mapIndexed { index, (name, coords) ->
            LocationBinding(
                kind = LocationBindingKind.EXACT_NAME,
                key = name,
                buildingName = buildingNameFor(name),
                latitude = coords.latitude,
                longitude = coords.longitude,
                accuracy = coords.accuracy,
                verified = index % 2 == 0,
            )
        }
}
