// 根工程只声明插件版本，不 apply —— 各模块自己决定用不用。
//
// 模块图（方案 B，见 docs/adr/0012-multi-site-session-and-cookie-allowlist.md）：
//   :app -> :core-signer / :core-campus / :core-clockin
//   :core-clockin -> :core-campus / :core-signer
//   :core-campus -> :core-signer
// 后两个纯模块复用这里声明的 kotlin.jvm 插件；include 清单在 settings.gradle.kts。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
