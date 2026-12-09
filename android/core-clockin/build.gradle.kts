// 纯 Kotlin JVM 模块：公寓晚打卡值守与首页双值守看板。
//
// 依赖方向固定为 :core-clockin -> :core-campus -> :core-signer；反方向由
// tests/test_android_module_boundaries.py 守门。零 Android Framework 依赖。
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
    implementation(project(":core-campus"))
    // 端口都是 suspend；`implementation` 不向下游暴露，所以这里要自己声明。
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
