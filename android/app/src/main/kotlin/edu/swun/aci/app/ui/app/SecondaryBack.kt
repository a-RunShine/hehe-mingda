package edu.swun.aci.app.ui.app

/**
 * 二级层与返回路径的**单一描述**（#126：「为『我的』名下所有二级页面与先锋诊断/教室面板
 * 补全明确的界面返回按钮及系统返回键支持」）。
 *
 * ## 为什么要一张表
 *
 * 返回行为散在每一屏里时，漏一屏的表现是「按返回直接退出应用」—— 它不报错、不崩溃、
 * 单测也看不见。把「这一层返回到哪、要不要界面按钮」集中成纯数据之后，
 * 新加一屏只要在枚举里加一项，编译器会逼着补 [SecondaryBackContract.backTarget]。
 */
enum class SecondaryLayer {
    /** 三页主壳本身（首页 / 课表 / 我的）。 */
    BASE,

    /** 首次启动的引导：必须走完，不给返回。 */
    ONBOARD_FIRST_LAUNCH,

    /** 从「关于」重新打开的引导 / 须知：给返回。 */
    ONBOARD_FROM_ABOUT,

    /** 登录页。 */
    LOGIN,

    /** 「我的」下一级页面。 */
    ME_SUB,

    /** 「我的」下二级（课表配置 → 洞察配置）。 */
    ME_SUB2,

    /** 先锋诊断 / 教室面板。 */
    PIONEER,

    /** 全屏教务网页（WebView）。 */
    FULLSCREEN_WEB,

    /** 地图选点弹层。 */
    MAP_PICKER,
}

/**
 * 返回路径判定（纯函数，JVM 单测可钉）。
 *
 * 这里只回答「返回应该落到哪一层」与「这一层要不要画一个可见的返回按钮」；
 * Compose 侧的 `BackHandler` 与按钮由源码契约测试（tests/test_android_source_contract.py）
 * 钉住调用点存在 —— 两者缺一不可：只有数据没有调用点 = 没实现；
 * 只有调用点没有数据 = 每一屏各写一套，迟早漏一屏。
 */
object SecondaryBackContract {

    /** 返回后应落到哪一层；null = 这一层不该有返回路径（首次启动引导）。 */
    fun backTarget(layer: SecondaryLayer): SecondaryLayer? = when (layer) {
        SecondaryLayer.BASE -> null
        SecondaryLayer.ONBOARD_FIRST_LAUNCH -> null
        SecondaryLayer.ONBOARD_FROM_ABOUT -> SecondaryLayer.BASE
        SecondaryLayer.LOGIN -> SecondaryLayer.BASE
        SecondaryLayer.ME_SUB -> SecondaryLayer.BASE
        SecondaryLayer.ME_SUB2 -> SecondaryLayer.ME_SUB
        SecondaryLayer.PIONEER -> SecondaryLayer.BASE
        SecondaryLayer.FULLSCREEN_WEB -> SecondaryLayer.BASE
        SecondaryLayer.MAP_PICKER -> SecondaryLayer.BASE
    }

    /**
     * 返回一次要弹掉几层栈。
     *
     * 三层链路（我的 → 课表配置 → 洞察配置）必须一次弹一层：一口气弹回「我的」
     * 会让用户找不到刚才那一屏，也会让「再返回一次」意外退出应用。
     */
    fun popCount(layer: SecondaryLayer): Int = when (layer) {
        SecondaryLayer.ME_SUB2 -> 1
        SecondaryLayer.ME_SUB -> 1
        else -> 0
    }

    /** 这一层是否需要**界面上的**返回按钮（不能只靠系统返回键）。 */
    fun needsVisibleBack(layer: SecondaryLayer): Boolean = when (layer) {
        SecondaryLayer.BASE, SecondaryLayer.ONBOARD_FIRST_LAUNCH -> false
        else -> true
    }
}
