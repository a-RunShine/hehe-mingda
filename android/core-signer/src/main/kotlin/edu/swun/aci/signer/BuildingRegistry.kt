package edu.swun.aci.signer

/**
 * 一栋楼：教室名的字母前缀 + 中文名 + 楼体坐标 + 教务里可能的其它写法。
 *
 * [latitude] / [longitude] 逐字取自 `docs/shared-assets/buildings.js` 的校园地图
 * 标注点，只用于地图展示。**提交点以 [submitOverride] 为准；没有覆盖时才原样
 * 提交地图原始值，且不得再做 GCJ-02 → WGS-84 纠偏。** 原始点是否等于教务接受的
 * WGS-84 逐栋不同：明德楼、慧智楼已实测可用；博识楼、博学楼已由实签证据改为
 * 覆盖点；博闻楼、智远楼、电子信息学院、神韵楼、舞韵楼、琴韵楼、群言堂使用
 * 2026-12-08 用户提供的实际可签点，见下。
 *
 * 2026-12-04 实签反证：M-222 提交 [明德楼] 的纠偏点
 * `30.5683323, 103.9669622` 后，`checkAllowSign` 返回 `NOT_IN_SCOPE`；
 * 用户实际能签的点是 `30.565224, 103.968895`，高德（GCJ-02）
 * `103.970882, 30.562433` 纠偏后为 `30.565140, 103.968683`，两者只差 22 m。
 * 地图原始点与用户实签点相差 51 m，纠偏点却相差 392 m —— 偏的是纠偏，不是楼。
 *
 * 2026-12-04 14:00 复核：H-302 用 [慧智楼] 的原始点
 * `30.565329, 103.968814`（未纠偏）签到成功，是第二个独立楼栋的实测支撑。
 * 完整取证与当时的验证边界（只有明德楼、慧智楼有实签证据）见
 * `docs/investigation/m222-not-in-scope-2026-12-04.md`。
 *
 * 2026-12-08 反证：BX-109 提交 [博学楼] 原始点 `30.5660859, 103.9718406`
 * 后 `checkAllowSign` 返回 `NOT_IN_SCOPE`；2026-11-26 同一门线性代数用
 * `30.568142, 103.969406`（旧 BW_BX 片区实测点）签成功。原始点与实测点
 * 相差 326 m，纠偏后只差 75 m —— `buildings.js` 的原始点不是同一基准。
 * 2026-12-08 用户又提供 7 组实际可签点（博闻楼、群言堂、电子信息学院、神韵楼、
 * 舞韵楼、琴韵楼、智远楼），确认 100% 准确，一并写入默认点；完整对照见
 * `docs/investigation/builtin-default-points-2026-12-08.md`。
 *
 * [submitOverride] 给「地图标注点与用户实签点差得稍远、但已拿到实测点」的
 * 楼栋用（目前有明德楼、博识楼、博学楼、博闻楼、智远楼、电子信息学院、神韵楼、
 * 舞韵楼、琴韵楼、群言堂）。没有覆盖时直接提交地图原始值。
 */
data class Building(
    /** 教室名的字母前缀（大写）；中文楼名没有前缀时为空串。 */
    val prefix: String,
    /** 标准中文名（确认清单与告警里显示这个名字）。 */
    val name: String,
    val latitude: Double,
    val longitude: Double,
    /**
     * 教务里出现过的其它写法。
     *
     * 为什么要它：教务的 `jasmc` 不是总能对上地图上的名字 —— 有的一栋楼只显示简称
     * （`敬文园` 对应地图的 `敬文园南楼`），有的带括号方位（`田径场（南区）` 对应
     * 地图的 `南区看台东`）。这些只能逐条登记，不能靠模糊匹配猜。
     */
    val aliases: List<String> = emptyList(),
    /**
     * 用户实签确认过的提交坐标；null = 直接用地图原始 [latitude] / [longitude]。
     *
     * 经纬度必须成对覆盖：过去拆成两个可独立为 null 的 Double 时，能构造出「只覆盖
     * 纬度」的半点，提交出去就是隔壁的纬度配原来的经度。
     */
    val submitOverride: SignCoordinates? = null,
) {

    /** 可提交的 WGS-84 纬度（有确认点用确认点，否则地图原始值；都不再纠偏）。 */
    val submitLatitude: Double get() = submitOverride?.latitude ?: latitude

    /** 可提交的 WGS-84 经度（有确认点用确认点，否则地图原始值；都不再纠偏）。 */
    val submitLongitude: Double get() = submitOverride?.longitude ?: longitude

    /**
     * 签到时真正提交的坐标（WGS-84）。
     *
     * 这是楼栋链路唯一的出口：`RoomRegistry` 的「前缀提议」、确认清单落成真实条目、
     * 后台扫描并入新教室都调它。地图原始值已是教务接受的 WGS-84，这里不再做基准面转换。
     */
    fun coords(accuracy: Int = 30): SignCoordinates =
        submitOverride?.copy(accuracy = accuracy)
            ?: SignCoordinates(latitude, longitude, accuracy)
}

/**
 * 教室名 -> 楼栋（用户 2026-12-01 给出的 12 条对照）。
 *
 * 与 #98 撤掉的「片区前缀猜坐标」差在哪：
 * - 片区时代前缀命中就**直接拿坐标去签**，一间没见过的 `BS-999` 会静默套用别人的点；
 * - 这里前缀只用来**提议**一个楼栋坐标，产物是「待确认教室」，用户确认前一律拒签。
 *
 * 两条查表通道，都是**全等**：
 * 1. **中文名**：`群言堂`、`同辉堂` 教务原样显示，直接对上；`田径场（南区）` 这类
 *    带方位括号的走 [Building.aliases]。比较前统一全/半角括号、去空白、忽略大小写。
 * 2. **字母前缀**：取开头连续的 ASCII 字母（`BX-202` -> `BX`、`gw417` -> `GW`），
 *    转大写后与表里的前缀全等。不做 startsWith：`MY-101` 不该因为 M 在册就被当成明德楼。
 */
object BuildingRegistry {

    /**
     * 15 个点位：12 栋带字母前缀的楼 + 3 个教务直接用中文名的场馆/看台。
     * 展示坐标均为 buildings.js 原始标注点；提交点按逐栋实签/用户确认证据决定。
     * **明德楼、慧智楼直接提交原始点；博识楼、博学楼、博闻楼、智远楼、电子信息学院、
     * 神韵楼、舞韵楼、琴韵楼、群言堂使用实测或用户确认点覆盖**（2026-12-08 BX-109
     * 反证与用户提供的 7 组坐标）；心韵楼、敬文园南楼、同辉堂、南区看台东仍用原始点，
     * 没有逐栋实签证据。见同目录 investigation 记录。
     */
    val all: List<Building> = listOf(
        Building(
            prefix = "BS", name = "博识楼",
            latitude = 30.5656754, longitude = 103.9730693,
            // 2026-11-25 08:30 BS-241 实签成功用的是 30.567822,103.97127；
            // 地图原始点离它 294 m，按 2026-12-08 BX-109 的反证不能再直接提交。
            submitOverride = SignCoordinates(30.567822, 103.97127, 30),
        ),
        Building(
            prefix = "BX", name = "博学楼",
            latitude = 30.5660859, longitude = 103.9718406,
            // 2026-11-26 19:00 线性代数 BX-112 用 BW_BX 实测点签成功；
            // 2026-12-08 08:30 BX-109 提交地图原始点被判 NOT_IN_SCOPE（差 326 m）。
            submitOverride = SignCoordinates(30.568142, 103.969406, 30),
        ),
        Building(
            prefix = "BW", name = "博闻楼",
            latitude = 30.5663795, longitude = 103.9719655,
            // 2026-12-08 用户提供并确认 100% 准确的实际可签点；不再借用 BX 的点。
            submitOverride = SignCoordinates(30.568222, 103.96968, 30),
        ),
        Building(
            prefix = "M", name = "明德楼",
            latitude = 30.5656219, longitude = 103.9691558,
            // 2026-12-04 用户实签确认的 M-222 可签点。地图原始点与它差 51 m，
            // 取用户点更稳；高德 GCJ 纠偏后与它只差 22 m，可作为交叉验证。
            submitOverride = SignCoordinates(30.565224, 103.968895, 30),
        ),
        Building(prefix = "H", name = "慧智楼", latitude = 30.565329, longitude = 103.968814),
        Building(
            prefix = "ZY", name = "智远楼",
            latitude = 30.5662135, longitude = 103.9683612,
            // 2026-12-08 用户提供并确认 100% 准确的实际可签点（离原始点 147.6 m）。
            submitOverride = SignCoordinates(30.565598, 103.966995, 30),
        ),
        Building(
            prefix = "JZ", name = "电子信息学院",
            latitude = 30.5662402, longitude = 103.9736294,
            // 2026-12-08 用户提供并确认 100% 准确的实际可签点。
            submitOverride = SignCoordinates(30.568842, 103.970604, 30),
        ),
        Building(
            prefix = "SY", name = "神韵楼",
            latitude = 30.5647346, longitude = 103.9716679,
            // 2026-12-08 用户提供并确认 100% 准确的实际可签点。
            submitOverride = SignCoordinates(30.565691, 103.9718, 30),
        ),
        Building(
            prefix = "WY", name = "舞韵楼",
            latitude = 30.5645462, longitude = 103.9713018,
            // 2026-12-08 用户提供并确认 100% 准确的实际可签点。
            submitOverride = SignCoordinates(30.56525, 103.97188, 30),
        ),
        Building(prefix = "XY", name = "心韵楼", latitude = 30.5648323, longitude = 103.9712397),
        Building(
            prefix = "QY", name = "琴韵楼",
            latitude = 30.5646604, longitude = 103.971014,
            // 2026-12-08 用户提供并确认 100% 准确的实际可签点。
            submitOverride = SignCoordinates(30.565195, 103.97135, 30),
        ),
        Building(
            prefix = "JWY", name = "敬文园南楼",
            latitude = 30.5669145, longitude = 103.9632287,
            aliases = listOf("敬文园"),
        ),
        Building(
            prefix = "", name = "群言堂",
            latitude = 30.5650575, longitude = 103.96943,
            // 2026-12-08 用户提供并确认 100% 准确的实际可签点（离原始点约 55 m）。
            submitOverride = SignCoordinates(30.564669, 103.96982, 30),
        ),
        Building(
            prefix = "", name = "同辉堂",
            latitude = 30.5649406, longitude = 103.9696791,
        ),
        Building(
            prefix = "", name = "南区看台东",
            latitude = 30.5665937, longitude = 103.9658266,
            aliases = listOf("田径场（南区）", "田径场(南区)", "田径场南区"),
        ),
    )

    /** 前缀查表（大写键）；空前缀的中文楼不参与。 */
    private val byPrefix: Map<String, Building> =
        all.filter { it.prefix.isNotEmpty() }.associateBy { it.prefix.uppercase() }

    /** 中文名 / 别名查表（归一化键）。 */
    private val byName: Map<String, Building> = buildMap {
        for (building in all) {
            put(normalizeName(building.name), building)
            for (alias in building.aliases) put(normalizeName(alias), building)
        }
    }

    /**
     * 教室名开头的字母前缀（大写）；没有字母开头就返回 null。
     *
     * 只认 ASCII 字母：中文楼名、纯数字、空串都不该被硬凑出一个前缀。
     */
    fun prefixOf(roomName: String?): String? {
        val text = roomName?.trim().orEmpty()
        if (text.isEmpty()) return null
        val letters = text.takeWhile { it in 'A'..'Z' || it in 'a'..'z' }
        return letters.ifEmpty { null }?.uppercase()
    }

    /**
     * 按中文名 / 别名 / 字母前缀查楼栋；都查不到返回 null（交给地图选点，不猜）。
     *
     * 中文名优先于前缀：`群言堂` 这类没有前缀的名字只能靠名字对上。
     */
    fun match(roomName: String?): Building? {
        val text = roomName?.trim().orEmpty()
        if (text.isEmpty()) return null
        byName[normalizeName(text)]?.let { return it }
        val prefix = prefixOf(text) ?: return null
        return byPrefix[prefix]
    }

    /**
     * 名字归一化：全角括号转半角、去掉所有空白、字母转大写。
     *
     * 为什么要这么松：教务的 `jasmc` 大小写与全半角不稳定（`田径场（南区）` / `田径场(南区)`、
     * `gw417` / `GW-417`），而这些差异都不改变「是哪栋楼」。
     * 但归一化只作用于**比较**，不改变落盘与显示的名字。
     */
    fun normalizeName(roomName: String?): String {
        val text = roomName?.trim().orEmpty()
        val sb = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                '（' -> sb.append('(')
                '）' -> sb.append(')')
                ' ', '\t', '\u00a0', '　' -> Unit
                else -> sb.append(ch.uppercaseChar())
            }
        }
        return sb.toString()
    }
}
