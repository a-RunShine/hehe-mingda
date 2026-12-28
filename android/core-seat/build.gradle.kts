// 纯 Kotlin JVM 模块：图书馆座位规则、选座分段算法、超星只读回包解析与 Cookie 白名单。
//
// 与 :core-signer / :core-campus / :core-clockin 一样零 Android Framework 依赖；
// 出现 `android.*` 时 compileKotlin 会因为没有 android.jar 直接失败。本模块刻意不依赖
// :core-signer：超星会话是独立作用域，不加入 CampusSite 四站枚举（ADR-0019）。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // 接口回包解析在纯 JVM 层完成，不依赖 Android 的 org.json。
    implementation(libs.kotlinx.serialization.json)
    // SeatReadApi 是 suspend 端口，阶段 2 的预约编排直接复用。
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit.jupiter.engine)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
    }
}
