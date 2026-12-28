// SWUN-ACI Android 客户端 —— Gradle 多模块根工程（Issue #77 / Slice 0）
//
// 为什么拆成多个模块：:core-signer / :core-campus / :core-clockin / :core-seat 都是**零 Android
// Framework 依赖**的纯 Kotlin JVM 模块，四态健康分类、URL 判定、Cookie 名单、JS 契约、
// 校园只读、晚打卡值守与图书馆座位规则全部在这里，可以用 JUnit5 在 JVM 上毫秒级跑完；:app 只放
// Android Framework 相关的东西（WebView / 通知 / 闹钟 / 前台服务）。
// 边界一旦被打破（纯模块里出现 android.* import），`tests/test_android_module_boundaries.py`
// 与纯 JVM 编译都会失败 —— 这是守门。

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "swun-aci-android"
include(":core-signer")
// 多系统校园会话的下游纯 Kotlin 模块（方案 B）：
//   :core-campus  校园只读工具 + 围栏 / 日历纯计算，依赖 :core-signer
//   :core-clockin 晚打卡值守 + 首页双值守看板，依赖 :core-signer / :core-campus
//   :core-seat    图书馆座位规则 / 选座分段 / 超星只读解析与 Cookie 白名单（不依赖 :core-signer）
// 跨模块 import 的范围由 tests/test_android_module_boundaries.py 守门。
include(":core-campus")
include(":core-clockin")
include(":core-seat")
include(":app")
