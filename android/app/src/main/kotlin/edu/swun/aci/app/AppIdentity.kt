package edu.swun.aci.app

/**
 * 对外身份：应用显示名。
 *
 * 开源发布后，App 以「民大,Hehe」出现在桌面、通知、桌面小组件与关于页。
 * 这是**唯一的一份 Kotlin 真源**：通知标题、渠道显示名、关于页与小组件说明都引用它，
 * 不再各写一处。`AndroidManifest.xml` 的 `android:label` 与资源文件里的读屏文案
 * 没法引用 Kotlin 常量，由 `tests/test_android_app_identity.py` 交叉比对。
 *
 * 注意：`applicationId`（正式包 `com.hehe.mingda`，调试包加 `.debug` 后缀）只在 `build.gradle.kts` 里定义；
 * `namespace` 与 Kotlin 包名仍是 `edu.swun.aci.*`，不跟着显示名改。
 */
object AppIdentity {
    const val DISPLAY_NAME = "民大,Hehe"
}
