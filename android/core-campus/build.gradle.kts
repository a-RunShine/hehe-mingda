// 纯 Kotlin JVM 模块：校园只读工具（空教室 / 校车 / 成绩 / 校历）与围栏 / 日历纯计算。
//
// 与 :core-signer 一样零 Android Framework 依赖；出现 `android.*` 时 compileKotlin
// 会因为没有 android.jar 直接失败。允许跨模块 import 的范围由
// tests/test_android_module_boundaries.py 守门。
plugins {
    alias(libs.plugins.kotlin.jvm)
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
    implementation(project(":core-signer"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
    }
}
