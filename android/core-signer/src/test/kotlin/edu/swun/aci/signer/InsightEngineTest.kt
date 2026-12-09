package edu.swun.aci.signer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 课表洞察的规则契约：**逐条与 `prototype-0.1.0` 标签里的原型 insight.html（v1.15.7）对拍**。
 *
 * 两种断言各守一半：
 *
 *  1. `原型 JS 对拍` —— 直接拿原型自己的 JavaScript 在 node 里跑出来的期望值
 *     （`src/test/resources/contract/insight_cases.json`，由 insight.html L424–763 的
 *     原函数生成），逐字段比 Kotlin 结果。原型改了公式而 Kotlin 没跟上，这里当场红。
 *  2. 单点用例 —— 把 #128 点名的三处分歧（早八/熬夜口径与档位、inferType 正则与
 *     优先级、gapMinutes 剔除课间休息）钉成可读的边界断言，避免「值对了但原因是错的」。
 *
 * 这些数字会直接印在首页卡片上，所以每一条口径都在这里钉住。
 */
class InsightEngineTest {

    private fun course(
        name: String,
        day: Int,
        start: Int,
        end: Int,
        weeks: String = "1-20",
        room: String = "BX-202",
    ) = CourseScheduleItem(
        kcm = name,
        kbid = "KB",
        jxbid = "JXB",
        kssj = "08:30",
        jssj = "09:15",
        jasmc = room,
        skxq = day,
        ksjc = start.toString(),
        jsjc = end.toString(),
        zcmc = weeks,
    )

    private fun schedule(vararg items: CourseScheduleItem) = SemesterSchedule(theorySchedule = items.toList())

    /** 没有手动覆盖时，类型就是课名推断的结果（来源为推测）。 */
    private fun infer(name: String) = CourseKindResolver.resolve(name, null).kind

    // ------------------------------------------------------------ 节次表 / 周过滤

    @Test
    @DisplayName("节次表与民大一致：第 1 节 08:30，第 9 节 19:00")
    fun periodTableMatchesSchool() {
        assertEquals(510, InsightEngine.periodStart(1))   // 08:30
        assertEquals(555, InsightEngine.periodEnd(1))     // 09:15
        assertEquals(1140, InsightEngine.periodStart(9))  // 19:00
        assertNull(InsightEngine.periodStart(0), "0 号是占位，不该算出一节课")
        assertNull(InsightEngine.periodStart(12), "越界节次必须是 null，不能静默当第 1 节")
    }

    @Test
    @DisplayName("周过滤按 zcmc 生效：非本周课程不参与任何指标")
    fun weekFilterRespectsZcmc() {
        val s = schedule(course("高等数学", 1, 1, 2, weeks = "2-6"), course("线性代数", 2, 1, 2, weeks = "1-20"))
        assertEquals(listOf("线性代数"), InsightEngine.weekCourses(s, 1).map { it.kcm })
        assertEquals(listOf("高等数学", "线性代数"), InsightEngine.weekCourses(s, 3).map { it.kcm })
    }

    // ------------------------------------------------------------ 原型 JS 对拍

    @Test
    @DisplayName("原型对拍：v1.15.7 的 10 组周次 × 天数所有指标逐字段一致")
    fun matchesPrototypeJsForEveryWeekAndDayCount() {
        val fixture = loadFixture()
        val courses = parseCourses(fixture)
        val termWeeks = fixture["termWeeks"]!!.jsonPrimitive.int
        val cases = fixture["cases"]!!.jsonArray
        assertTrue(cases.size >= 10, "对拍样本太少：" + cases.size)

        for (case in cases) {
            val obj = case.jsonObject
            val week = obj["week"]!!.jsonPrimitive.int
            val days = obj["days"]!!.jsonPrimitive.int
            val schedule = SemesterSchedule(theorySchedule = courses)
            val where = "第 $week 周 / $days 天"

            val period = obj["period"]!!.jsonObject
            val p = InsightEngine.periodPortrait(schedule, week)!!
            assertEquals(period.int("morning"), p.morning, "上午节数 $where")
            assertEquals(period.int("afternoon"), p.afternoon, "下午节数 $where")
            assertEquals(period.int("evening"), p.evening, "晚间节数 $where")
            assertEquals(period.int("total"), p.morning + p.afternoon + p.evening, "总节数 $where")
            assertEquals(period.int("earlyBlocks"), p.earlyBlocks, "早八**块数** $where")
            assertEquals(period.int("earlyPercent"), p.earlyPercent, "早八占比 $where")
            assertEquals(period.str("earlyLevel"), p.earlyLevel, "早八档位 $where")
            assertEquals(period.int("lateBlocks"), p.lateBlocks, "熬夜**块数** $where")
            assertEquals(period.int("latePercent"), p.latePercent, "熬夜占比 $where")
            assertEquals(period.str("lateLevel"), p.lateLevel, "熬夜档位 $where")
            assertEquals(period.int("maxConsec"), p.maxConsec, "最长连堂 $where")
            assertEquals(period.int("consecCount"), p.consecCount, "连堂次数 $where")
            assertEquals(period.int("gapCount"), p.gapCount, "尴尬空档次数 $where")
            assertEquals(period.int("gapMinutes"), p.gapMinutes, "尴尬空档分钟（剔除课间休息）$where")

            val daily = obj["daily"]!!.jsonArray.map { it.jsonPrimitive.int }
            val t = InsightEngine.tuition(schedule, week, 5500, days, 3, termWeeks)
            assertEquals(daily, t.dailyLessons, "每日节数 $where")
            assertEquals(obj.dbl("tuitionPerAnnual5500"), t.perLesson, 1e-9, "每节价值 $where")
            assertEquals(obj.int("breakMinutes"), InsightEngine.weekBreakMinutes(schedule, week), "课间总时长 $where")
            val progress = obj["progress"]!!.jsonObject
            val sp = InsightEngine.semesterProgress(schedule, week, termWeeks)
            assertEquals(progress.int("totalLessons"), sp.totalLessons, "学期总节数 $where")
            assertEquals(progress.int("finishedLessons"), sp.finishedLessons, "已上节数 $where")
            assertEquals(progress.int("percent"), sp.percent, "进度百分比 $where")
            assertEquals(progress.int("fullDayEquivalent"), sp.fullDayEquivalent, "折合满课天数 $where")
            assertEquals(progress.int("remainingWeeks"), sp.remainingWeeks, "考试周倒计时 $where")
            assertEquals(progress.int("remainBeforeExam"), sp.remainBeforeExam, "考前剩余节数 $where")

            val h = InsightEngine.healthIndex(schedule, week, days)!!
            val hj = obj["health"]!!.jsonObject
            assertEquals(hj.int("score"), h.score, "健康分 $where")
            assertEquals(hj.str("level"), h.level, "健康头衔 $where")
            assertEquals(hj.int("missRate"), h.missRate, "早餐缺失率 $where")
            assertEquals(hj.int("earlyDays"), h.earlyDays, "早八天数 $where")
            assertEquals(hj.int("days"), h.days, "参与天数 $where")
            assertEquals(hj.str("breakfastTag"), h.breakfastTag, "早餐标签 $where")
            assertEquals(hj.int("latest"), h.latest, "最晚下课 $where")
            assertEquals(hj.int("earliest"), h.earliest, "最早上课 $where")
            assertEquals(hj.str("nightRisk"), h.nightRisk, "熬夜风险 $where")
            assertEquals(hj.int("nightRiskLevel"), h.nightRiskLevel, "熬夜档 $where")
            assertEquals(hj.int("breath"), h.breath, "喘息半天 $where")
            assertEquals(hj.int("totalHalf"), h.totalHalf, "总半天 $where")
            assertEquals(hj.str("advice"), h.advice, "建议文案 $where")

            val pr = InsightEngine.prisonIndex(schedule, week, days)!!
            val pj = obj["prison"]!!.jsonObject
            assertEquals(pj.int("score"), pr.score, "坐牢分 $where")
            assertEquals(pj.str("level"), pr.level, "刑期档 $where")
            assertEquals(pj.int("chain4"), pr.chain4, "4 节连堂段数 $where")
            assertEquals(pj.int("maxMin"), pr.maxMin, "最长连续分钟 $where")
            assertEquals(pj.int("maxPeriods"), pr.maxPeriods, "最长连续节数 $where")
            assertEquals(pj.int("amDays"), pr.amDays, "上午坐牢天数 $where")
            assertEquals(pj.int("pmDays"), pr.pmDays, "下午坐牢天数 $where")
            assertEquals(pj.int("fullDays"), pr.fullDays, "全天坐牢天数 $where")
            assertEquals(
                pj["flags"]!!.jsonArray.map { it.jsonPrimitive.int },
                pr.flags, "日历格标记 $where")
            assertEquals(pj.str("roast"), pr.roast, "吐槽文案 $where")
            assertEquals(pj["maxDay"] != null && pj["maxDay"]!!.jsonPrimitive.content != "null",
                pr.maxDay != null, "最长日是否为空 $where")

            val f = InsightEngine.freeBlocks(schedule, week, days)
            val fj = obj["free"]!!.jsonObject
            assertEquals(fj.int("totalMinutes"), f.totalMinutes, "空闲总分钟 $where")
            assertEquals(fj.int("averageMinutes"), f.averageMinutes, "日均空闲 $where")
            assertEquals(fj.int("longCount"), f.longCount, "大段个数 $where")
            assertEquals(fj.int("longMinutes"), f.longMinutes, "大段分钟 $where")
            assertEquals(fj.int("shortCount"), f.shortCount, "短空闲个数 $where")
            assertEquals(fj.int("shortMinutes"), f.shortMinutes, "短空闲分钟 $where")
            assertEquals(fj.int("fragCount"), f.fragCount, "碎片个数 $where")
            assertEquals(fj.int("fragMinutes"), f.fragMinutes, "碎片分钟 $where")
        }
    }

    @Test
    @DisplayName("原型对拍：inferType 逐门课与原型同结果（含优先级）")
    fun inferTypeMatchesPrototypeForEveryCourse() {
        val fixture = loadFixture()
        for (item in fixture["inferType"]!!.jsonArray) {
            val obj = item.jsonObject
            val name = obj.str("name")
            val kind = when (obj.str("kind")) {
                "major" -> InsightEngine.CourseKind.MAJOR
                "pub" -> InsightEngine.CourseKind.PUB
                "ele" -> InsightEngine.CourseKind.ELE
                "exp" -> InsightEngine.CourseKind.EXP
                else -> error("原型给了未知类型：" + obj.str("kind"))
            }
            assertEquals(kind, infer(name), "inferType($name)")
        }
    }

    @Test
    @DisplayName("原型对拍：类型画像 498 节 / 26 学分 / 含金量 19.2（v1.15.7 环心数字）")
    fun typePortraitMatchesPrototypeTotals() {
        val fixture = loadFixture()
        val courses = parseCourses(fixture)
        val expected = fixture["typePortrait"]!!.jsonObject
        val credits = mapOf(
            "高等数学（上）" to 4.5, "线性代数" to 4.0, "计算机组成原理" to 3.0,
            "计算机组成原理实验" to 0.5, "数字逻辑与数字电路实验" to 1.0,
            "资源库建设与智能处理实践" to 3.0, "团队沟通与激励" to 1.0,
            "应用程序编程接口开发" to 1.0, "软件质量保证与测试" to 2.0,
            "计算机科学与技术引论" to 1.5, "软件项目管理" to 2.0,
            "软件工程学期实训(二)" to 2.5,
        )
        val t = InsightEngine.typePortrait(SemesterSchedule(theorySchedule = courses), credits)
        assertEquals(expected.int("totalLessons"), t.totalLessons, "总节数")
        assertEquals(expected.dbl("totalCredits"), t.totalCredits, 1e-9, "总学分")
        assertEquals(expected.int("majorLessons"), t.majorLessons, "专业课节数")
        assertEquals(expected.int("softLessons"), t.softLessons, "水课节数")
        assertEquals(expected.dbl("creditsGold"), t.creditsGold, 1e-9, "学分含金量")
        assertEquals(498, t.totalLessons, "原型 v1.15.7 环心写死对拍：498 节")
        assertEquals(26.0, t.totalCredits, 1e-9, "原型 v1.15.7 环心写死对拍：26 学分")
    }

    // ------------------------------------------------------------ 学期进度 / 学费

    @Test
    @DisplayName("学期进度：已上按整周累加，包含本周")
    fun semesterProgressCountsWholeWeeks() {
        // 每周 2 节 × 2 周 = 4 节；第 2 周时 4 节都算已上（含本周尚未上的课）。
        val s = schedule(course("课A", 1, 1, 2, weeks = "1-2"))
        val p = InsightEngine.semesterProgress(s, 2, 20)
        assertEquals(4, p.totalLessons)
        assertEquals(4, p.finishedLessons)
        assertEquals(100, p.percent)
        assertEquals(18, p.remainingWeeks)
    }

    @Test
    @DisplayName("学期进度：按周累加而不是按「条 × 最长周数」，碎片排课不虚增")
    fun semesterProgressDoesNotInflateFragmentedWeeks() {
        // 同一门课三条排课分别是 1-2 / 3-4 / 5 周：真实 2+2+1 = 5 周，不是 3 条 × 5 周。
        val s = schedule(
            course("碎片", 1, 1, 2, weeks = "1-2"),
            course("碎片", 2, 1, 2, weeks = "3-4"),
            course("碎片", 3, 1, 2, weeks = "5"),
        )
        val p = InsightEngine.semesterProgress(s, 20, 20)
        assertEquals(10, p.totalLessons, "2 节 × (2+2+1) 周 = 10 节")
        assertEquals(10, p.finishedLessons)
    }

    @Test
    @DisplayName("学费：每节价值 = 年学费 ÷ 学期总节数，已燃烧向下取整")
    fun tuitionDerivesFromSemesterTotal() {
        val s = schedule(course("课A", 1, 1, 2, weeks = "1-2"))
        val t = InsightEngine.tuition(s, 1, annualFee = 1000, days = 7, todayIndex = 1)
        // 总 4 节，每节 250；第 1 周已上 2 节 → 500。
        assertEquals(250.0, t.perLesson, 0.0001)
        assertEquals(500, t.burned)
        assertEquals(2, t.todayLessons)
        assertEquals(500, t.todayValue)
    }

    @Test
    @DisplayName("学费：当天无课时为 0，不显示负数或 NaN")
    fun tuitionOnDayWithoutClassIsZero() {
        val s = schedule(course("课A", 1, 1, 2, weeks = "1-2"))
        val t = InsightEngine.tuition(s, 1, annualFee = 1000, days = 7, todayIndex = 3)
        assertEquals(0, t.todayLessons)
        assertEquals(0, t.todayValue)
        assertEquals(0, t.dailyLessons[2])
    }

    @Test
    @DisplayName("总节数为 0 时每节价值为 0，不出现除零")
    fun tuitionWithEmptySchedule() {
        val t = InsightEngine.tuition(SemesterSchedule(), 1, annualFee = 6000, days = 7, todayIndex = 1)
        assertEquals(0.0, t.perLesson, 0.0001)
        assertEquals(0, t.burned)
    }

    // ------------------------------------------------------------ 时段 / 早八 / 熬夜

    @Test
    @DisplayName("早八固定按第 1 节：08:30 上课即计为早八")
    fun earlyClassCountsSectionOne() {
        val s = schedule(
            course("早八课", 1, 1, 2),
            course("上午晚点", 2, 3, 4),
        )
        val h = InsightEngine.healthIndex(s, 1, 7)
        assertEquals(1, h!!.earlyDays, "只有第 1 节算早八，第 3 节不算")
        assertEquals(510, h.earliest)
    }

    @Test
    @DisplayName("早八占比按**课块数**而不是节数：1-4 节连上只算 1 块")
    fun earlyPercentCountsBlocksNotLessons() {
        val s = schedule(course("一大块", 1, 1, 4))
        val p = InsightEngine.periodPortrait(s, 1)!!
        assertEquals(1, p.earlyBlocks, "一段 1-4 节是 1 个课块")
        assertEquals(25, p.earlyPercent, "1 块 ÷ 4 节 = 25%，不是 4/4=100%")
    }

    @Test
    @DisplayName("熬夜占比按**课块数**：9-11 节一段只算 1 块")
    fun latePercentCountsBlocksNotLessons() {
        val s = schedule(course("晚课", 1, 9, 11))
        val p = InsightEngine.periodPortrait(s, 1)!!
        assertEquals(1, p.lateBlocks)
        assertEquals(33, p.latePercent, "1 块 ÷ 3 节 = 33%")
    }

    @Test
    @DisplayName("早八档位阈值（v1.15.7）：≥40 重度 / ≥20 中度 / 其余轻度")
    fun earlyLevelThresholds() {
        // 1 个第 1 节课块 + 4 节其它 = 1/5 = 20% → 中度
        val mid = schedule(course("早八", 1, 1, 1), course("其它", 1, 3, 6))
        assertEquals(20, InsightEngine.periodPortrait(mid, 1)!!.earlyPercent)
        assertEquals("中度受害者", InsightEngine.periodPortrait(mid, 1)!!.earlyLevel)

        // 1/3 = 33% → 仍是中度（旧阈值 40 才是重度）
        val third = schedule(course("早八", 1, 1, 1), course("其它", 1, 3, 4))
        assertEquals("中度受害者", InsightEngine.periodPortrait(third, 1)!!.earlyLevel)

        // 2/5 = 40% → 重度
        val heavy = schedule(
            course("早八一", 1, 1, 1), course("早八二", 2, 1, 1),
            course("其它", 1, 3, 5),
        )
        assertEquals(40, InsightEngine.periodPortrait(heavy, 1)!!.earlyPercent)
        assertEquals("重度受害者", InsightEngine.periodPortrait(heavy, 1)!!.earlyLevel)
    }

    @Test
    @DisplayName("熬夜档位阈值（v1.15.7）：≥25 昼夜颠倒 / ≥10 资深夜猫 / >0 偶尔 / 0 从不")
    fun lateLevelThresholds() {
        fun levelOf(vararg items: CourseScheduleItem) =
            InsightEngine.periodPortrait(schedule(*items), 1)!!.let { it.latePercent to it.lateLevel }

        assertEquals(0 to "从不熬夜", levelOf(course("白天", 1, 1, 4)))
        assertEquals(50 to "昼夜颠倒型", levelOf(course("晚课", 1, 9, 10)))
        assertEquals(50 to "昼夜颠倒型", levelOf(course("纯晚课", 1, 9, 10), course("纯晚课2", 2, 9, 10)))
        // 1 块晚课（2 节）÷ 10 节 = 10% → 资深夜猫（≥10）
        assertEquals(10 to "资深夜猫型", levelOf(course("晚课", 1, 9, 10), course("白天", 2, 1, 8)))
        // 1 块晚课（2 节）÷ 12 节 = 8% → 偶尔熬夜（>0 且 <10）
        assertEquals(8 to "偶尔熬夜型", levelOf(course("晚课", 1, 9, 10), course("白天", 2, 1, 10)))
    }

    @Test
    @DisplayName("时段卡不受「统计天数」影响：computeBundle(week) 没有 days 参数")
    fun periodPortraitIgnoresInsightDays() {
        val s = schedule(
            course("周六课", 6, 1, 4),
            course("周一课", 1, 5, 6),
        )
        val p = InsightEngine.periodPortrait(s, 1)!!
        assertEquals(6, p.morning + p.afternoon + p.evening, "周六的课也必须算进时段分布")
    }

    @Test
    @DisplayName("空周整卡隐藏：健康 / 坐牢 / 时段返回 null，绝不显示 0 分")
    fun emptyWeekHidesCards() {
        val s = schedule(course("只有第 3 周", 1, 1, 2, weeks = "3"))
        assertNull(InsightEngine.healthIndex(s, 1, 7))
        assertNull(InsightEngine.prisonIndex(s, 1, 7))
        assertNull(InsightEngine.periodPortrait(s, 1))
    }

    @Test
    @DisplayName("时段按开始时间分档：<12:00 上午、12:00–17:59 下午、≥18:00 晚间")
    fun periodBucketsUseStartTime() {
        val s = schedule(
            course("上午", 1, 1, 2),
            course("下午", 2, 5, 6),
            course("晚间", 3, 9, 11),
        )
        val p = InsightEngine.periodPortrait(s, 1)!!
        assertEquals(2, p.morning)
        assertEquals(2, p.afternoon)
        assertEquals(3, p.evening)
    }

    @Test
    @DisplayName("连堂按原型截断：同课 1-2 与 3-4 起点晚于终点，分成两段")
    fun consecutiveMergesSameCourse() {
        val adjacent = schedule(
            course("长课", 1, 1, 2),
            course("长课", 1, 3, 4),
        )
        val split = InsightEngine.periodPortrait(adjacent, 1)!!
        assertEquals(2, split.maxConsec, "1-2 与 3-4 不并成 4 节")
        assertEquals(2, split.consecCount, "两段长度为 2 的连堂")

        val oneRow = schedule(course("长课", 1, 1, 4))
        val whole = InsightEngine.periodPortrait(oneRow, 1)!!
        assertEquals(4, whole.maxConsec, "单条 1-4 仍是一段 4 节")
        assertEquals(1, whole.consecCount)

        val overlap = schedule(
            course("长课", 1, 1, 3),
            course("长课", 1, 2, 4),
        )
        val merged = InsightEngine.periodPortrait(overlap, 1)!!
        assertEquals(4, merged.maxConsec, "节次重叠（起点不晚于上一段终点）才并成一段")
        assertEquals(1, merged.consecCount)
    }

    @Test
    @DisplayName("尴尬空档：恰好隔 1 节才计，跨 2 节不算")
    fun gapCountsExactlyOneFreeSection() {
        val oneGap = schedule(course("A", 1, 1, 2), course("B", 1, 4, 5))
        assertEquals(1, InsightEngine.periodPortrait(oneGap, 1)!!.gapCount)

        val twoGap = schedule(course("A", 1, 1, 2), course("C", 1, 5, 6))
        assertEquals(0, InsightEngine.periodPortrait(twoGap, 1)!!.gapCount)
    }

    @Test
    @DisplayName("gapMinutes 只算那节空档本身，正常课间休息（10/15/20 分钟）不计入")
    fun gapMinutesExcludesInterClassBreaks() {
        // 1-2 节（08:30–10:05）与 4-5 节（11:15–12:00）之间恰好空出第 3 节。
        // 第 3 节本身是 10:25–11:10 = 45 分钟；两课之间的墙钟空档是 70 分钟
        // （含课间 10:05→10:25 与 11:10→11:15 共 15 分钟），必须只算 45。
        val s = schedule(course("A", 1, 1, 2), course("B", 1, 4, 5))
        val p = InsightEngine.periodPortrait(s, 1)!!
        assertEquals(1, p.gapCount)
        assertEquals(45, p.gapMinutes, "只累计空档那一节自身的 45 分钟")
        assertEquals(70, InsightEngine.weekBreakMinutes(s, 1), "课间总时长是另一项指标，仍是 70")
    }

    // ------------------------------------------------------------ 坐牢

    @Test
    @DisplayName("坐牢：相连的 1-8 节合成一段，chain4 按段计一次")
    fun prisonMergesAdjacentCoursesIntoOneSegment() {
        val s = schedule(
            course("A", 1, 1, 4),
            course("B", 1, 5, 8),
        )
        val p = InsightEngine.prisonIndex(s, 1, 7)!!
        assertEquals(1, p.chain4, "1-4 与 5-8 相邻，属同一段连堂，只计一次")
        assertEquals(8, p.maxPeriods)
        assertTrue(p.score in 0..100)
        assertEquals(7, p.flags.size)
    }

    // ------------------------------------------------------------ 空闲 / 类型

    @Test
    @DisplayName("空闲块：整天满课的当天没有空闲，其余 6 天各是一整块")
    fun freeBlockCategories() {
        val s = schedule(course("满课", 1, 1, 11))
        val f = InsightEngine.freeBlocks(s, 1, 7)
        assertEquals(6, f.longCount, "周 1 被 1-11 节占满，其余 6 天整天是整块空闲")
        assertTrue(f.bestMinutes > 0, "整块空闲的分钟数必须算出来")
        assertTrue(f.bestDay != null, "有整块空闲就必须给得出最空的一天")
    }

    @Test
    @DisplayName("课程类型：实验 / 实训归实验课，思政英语归公共课，其余专业课")
    fun courseTypeInference() {
        assertEquals(InsightEngine.CourseKind.EXP, infer("计算机组成原理实验"))
        assertEquals(InsightEngine.CourseKind.EXP, infer("软件工程学期实训(二)"))
        assertEquals(InsightEngine.CourseKind.PUB, infer("大学英语"))
        assertEquals(InsightEngine.CourseKind.PUB, infer("马克思主义基本原理"))
        assertEquals(InsightEngine.CourseKind.MAJOR, infer("计算机组成原理"))
    }

    @Test
    @DisplayName("分类优先级（v1.15.7 同序）：实验 > 公共 > 选修 > 思政英语 > 专业课")
    fun courseTypeInferencePriority() {
        // 「实验」先于「选修」：实验选修课归实验课
        assertEquals(InsightEngine.CourseKind.EXP, infer("实验选修"))
        // 「上机」也属实验（旧实现漏了它）
        assertEquals(InsightEngine.CourseKind.EXP, infer("程序设计上机"))
        // 「美育」整词属公共课，先于「选修/通识」判定
        assertEquals(InsightEngine.CourseKind.PUB, infer("美育"))
        // 「军事理论」与「军事」同属公共课（旧实现把军事理论漏了）
        assertEquals(InsightEngine.CourseKind.PUB, infer("军事理论"))
        // 选修关键词：通识 / 美育鉴赏 / 艺术鉴赏
        assertEquals(InsightEngine.CourseKind.ELE, infer("通识选修"))
        // 原型把「美育」整词放在公共课正则里、且排在选修之前，所以「美育鉴赏」实际归公共课。
        // 这是 v1.15.7 的真实行为（insight.html L562–563 同序），照搬而不"修正"。
        assertEquals(InsightEngine.CourseKind.PUB, infer("美育鉴赏"))
        assertEquals(InsightEngine.CourseKind.ELE, infer("艺术鉴赏"))
        // 思政 / 英语仍归公共课
        assertEquals(InsightEngine.CourseKind.PUB, infer("思想道德与法治"))
        assertEquals(InsightEngine.CourseKind.PUB, infer("英语听说"))
        // 注意：原型这一版「心理健康」属公共课，「心理健康」含「健康」不干扰
        assertEquals(InsightEngine.CourseKind.PUB, infer("大学生心理健康"))
        assertEquals(InsightEngine.CourseKind.MAJOR, infer("线性代数"))
    }

    @Test
    @DisplayName("类型画像：同名多条排课只计一次学分，节数逐条累加")
    fun typePortraitAccumulatesLessonsButSingleCredits() {
        val s = schedule(
            course("高等数学", 1, 1, 2, weeks = "1-2"),
            course("高等数学", 3, 1, 2, weeks = "1-2"),
        )
        val t = InsightEngine.typePortrait(s, credits = mapOf("高等数学" to 4.5))
        // 两条排课各 2 节 × 2 周 = 4 节，合计 8 节；学分只算一次 4.5。
        assertEquals(8, t.totalLessons)
        assertEquals(4.5, t.totalCredits, 0.0001)
    }

    @Test
    @DisplayName("类型画像：课名带教学班号后缀也要吃到真学分（高等数学Ⅰ（上）(13) → 4.5）")
    fun typePortraitMatchesCreditsAcrossClassSuffix() {
        val s = schedule(course("高等数学Ⅰ（上）(13)", 1, 1, 2, weeks = "1-2"))
        val t = InsightEngine.typePortrait(s, credits = mapOf("高等数学Ⅰ（上）" to 4.5))
        assertEquals(4.5, t.totalCredits, 0.0001, "带 (13) 后缀的课名必须能对上教务学分工")
        assertEquals("高等数学Ⅰ（上）", InsightEngine.bareCourseName("高等数学Ⅰ（上）(13)"))
    }

    @Test
    @DisplayName("类型画像：推测门数按课程门数计，同名多条排课不重复算")
    fun typePortraitCountsInferredCoursesByName() {
        val s = schedule(
            course("高等数学", 1, 1, 2),
            course("高等数学", 3, 1, 2),
            course("大学英语", 4, 1, 2),
        )
        val t = InsightEngine.typePortrait(s)
        assertEquals(2, t.inferredCourses, "高等数学两条排课 + 大学英语 = 2 门，不是 3 条")
    }

    @Test
    @DisplayName("类型画像：手动覆盖过的课不再计入推测门数")
    fun typePortraitExcludesManualOverridesFromInferredCount() {
        val s = schedule(course("高等数学", 1, 1, 2), course("大学英语", 4, 1, 2))
        val t = InsightEngine.typePortrait(
            s,
            overrides = mapOf("大学英语" to InsightEngine.CourseLabelOverride(type = "ele")),
        )
        assertEquals(1, t.inferredCourses, "手动改过类型的课来源是「手动」，不算推测")
    }

    @Test
    @DisplayName("类型卡脚注：N=0 不出现「按课名推测」，N>0 在原脚注后追加正确门数")
    fun typeFootnoteOnlyShowsWhenInferredCoursesExists() {
        val base = "类型按课名推断；学分取自教务 queryCourseInfo（3 门）"
        assertEquals(base, InsightEngine.typeFootnote(base, 0), "没有推测课时不能凭空多说一句")
        assertTrue(!InsightEngine.typeFootnote(base, 0).contains("按课名推测"))
        val withInferred = InsightEngine.typeFootnote(base, 3)
        assertTrue(withInferred.startsWith(base), "原脚注要保留，只在后面追加")
        assertTrue(withInferred.endsWith("其中 3 门按课名推测"), "N 要如实显示：$withInferred")
    }

    @Test
    @DisplayName("课程类型行：类型 · 来源，水课后缀原样跟在后面")
    fun courseKindLineJoinsKindSourceAndWaterSuffix() {
        assertEquals(
            "专业课 · 推测",
            InsightEngine.courseKindLine(InsightEngine.CourseKind.MAJOR, CourseKindSource.INFERRED),
        )
        assertEquals(
            "选修课 · 手动 · 计入水课",
            InsightEngine.courseKindLine(
                InsightEngine.CourseKind.ELE,
                CourseKindSource.MANUAL,
                waterText = " · 计入水课",
            ),
        )
    }

    // ------------------------------------------------------------ 夹具

    private fun loadFixture(): JsonObject {
        val file = locateFixture()
        assertTrue(file.isFile, "找不到对拍夹具：insight_cases.json")
        return Json.parseToJsonElement(file.readText()).jsonObject
    }

    /** 从工作目录往上找 `src/test/resources/contract/insight_cases.json`（Gradle 与 IDE 都能跑）。 */
    private fun locateFixture(): File {
        var current: File? = File(System.getProperty("user.dir")).absoluteFile
        while (current != null) {
            val candidate = File(current, "src/test/resources/contract/insight_cases.json")
            if (candidate.isFile) return candidate
            current = current.parentFile
        }
        throw IllegalStateException(
            "找不到 insight_cases.json（工作目录=" + System.getProperty("user.dir") + "）")
    }

    private fun parseCourses(fixture: JsonObject): List<CourseScheduleItem> =
        fixture["courses"]!!.jsonArray.map { element ->
            val obj = element.jsonObject
            CourseScheduleItem(
                kcm = obj.str("kcm"),
                kbid = "KB",
                jxbid = "JXB",
                kssj = "08:30",
                jssj = "09:15",
                jasmc = "BX-202",
                skxq = obj.int("skxq"),
                ksjc = obj.str("ksjc"),
                jsjc = obj.str("jsjc"),
                zcmc = obj.str("zcmc"),
            )
        }

    private fun JsonObject.value(key: String): JsonPrimitive = this[key]!!.jsonPrimitive
    private fun JsonObject.int(key: String): Int = value(key).int
    private fun JsonObject.dbl(key: String): Double = value(key).double
    private fun JsonObject.str(key: String): String = value(key).content
}
