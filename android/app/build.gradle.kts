// Android 壳模块：只放 Framework 相关的东西（WebView / 通知 / 闹钟 / 前台服务 / Compose UI）。
//
// 业务契约（四态分类、Cookie 名单、JS 拼装）全部在 :core-signer 里 —— 这里 import 它，
// 不重写一遍。重写一遍的后果是同一个判定在 UI 进程与后台服务里出现两份实现。
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/** 构建当天（本地时区），给「我的」页底部版本行用。 */
val buildDate: String = SimpleDateFormat("yyyy-MM-dd").format(Date())

// 发布签名：优先读环境变量（公开仓库 CI 用 Secrets 注入），本地仍兼容
// keystore.properties（不入库）。文件不存在，或存在但缺密钥 / 密钥文件时，
// release 照样编出未签名包，不把残缺配置送进 signingConfig（那会让 assembleRelease 失败）。
//
// 环境变量名是 O3 的公开 CI 工作流要用的对外契约：
//   HEHE_MINGDA_KEYSTORE_FILE / HEHE_MINGDA_STORE_PASSWORD /
//   HEHE_MINGDA_KEY_ALIAS / HEHE_MINGDA_KEY_PASSWORD
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) keystorePropsFile.inputStream().use { load(it) }
}

/** 环境变量优先，缺省回落到 keystore.properties 的同名字段。 */
fun signingValue(envName: String, propName: String): String =
    System.getenv(envName)?.trim()?.takeIf { it.isNotEmpty() }
        ?: keystoreProps.getProperty(propName)?.trim().orEmpty()

val releaseStorePath = signingValue("HEHE_MINGDA_KEYSTORE_FILE", "storeFile")
val releaseStorePassword = signingValue("HEHE_MINGDA_STORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingValue("HEHE_MINGDA_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingValue("HEHE_MINGDA_KEY_PASSWORD", "keyPassword")
val releaseStoreFile = releaseStorePath.takeIf { it.isNotEmpty() }?.let { rootProject.file(it) }
val hasReleaseSigning = releaseStoreFile != null && releaseStoreFile.isFile &&
    releaseStorePassword.isNotEmpty() &&
    releaseKeyAlias.isNotEmpty() &&
    releaseKeyPassword.isNotEmpty()
if (keystorePropsFile.isFile && !hasReleaseSigning) {
    logger.warn("keystore.properties 缺少密钥或密钥文件，release 将不签名")
}


android {
    namespace = "edu.swun.aci.app"
    compileSdk = 36
    // backdrop / shapes 的 AAR 声明 minCompileSdk=36；显式钉 36 的 build-tools，
    // 免得 AGP 8.7 默认去拉 35.0.0 与 android-36 平台错位。
    buildToolsVersion = "36.0.0"

    defaultConfig {
        // 公开身份：系统把新版当新 App（旧版不能覆盖安装，本地数据不迁移）。
        // namespace / Kotlin 包名仍是 edu.swun.aci.*，不跟着改。
        applicationId = "com.hehe.mingda"
        minSdk = 26
        targetSdk = 35
        versionCode = 15
        versionName = "0.2.7"
        // 「我的」页底部那行是 `民大,Hehe vX · 日期`：日期取构建当天，不手写死。
        buildConfigField("String", "BUILD_DATE", "\"$buildDate\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    if (hasReleaseSigning && releaseStoreFile != null) {
        signingConfigs {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            // Slice 0 只有 debug 包：它是真机验证用的 APK，不上架。
            isMinifyEnabled = false
            // 调试包与正式包同机共存：包名加 .debug，数据目录、FileProvider 与通知互不干扰。
            applicationIdSuffix = ".debug"
            // 同一部手机上桌面图标会同时出现两个，调试包加后缀方便辨认。
            resValue("string", "app_name", "民大,Hehe 调试")
        }
        release {
            isMinifyEnabled = false
            resValue("string", "app_name", "民大,Hehe")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = false
            isReturnDefaultValues = true
        }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }

    // AGP 8.7 的 lintVital 在 Kotlin 2.2 的 UAST 上会抛 IncompatibleClassChangeError
    // （NonNullableMutableLiveDataDetector），与业务代码无关。
    // 只关掉 release 构建里的 vital 检查，让 assembleRelease 能出包；
    // lint 错误本身仍然算失败，调试入口是 `gradle :app:lintDebug`。
    lint {
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":core-signer"))
    // 多系统校园会话的下游纯 Kotlin 模块（#350 先立地基，后续票填内容）。
    implementation(project(":core-campus"))
    implementation(project(":core-clockin"))
    // 图书馆座位：规则 / 选座分段 / 超星只读解析与 Cookie 白名单（纯 JVM）。
    implementation(project(":core-seat"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.work.runtime.ktx)

    // 液态玻璃：backdrop 做 SDF 折射 + 高斯模糊 + vibrancy，shapes 提供 Capsule。
    implementation(libs.backdrop)
    implementation(libs.kyant.shapes)
    implementation(libs.zxing.core)

    // 凭据加密：Android Keystore 保管主密钥 + Tink AEAD。
    // **不用** androidx.security:security-crypto —— 它已废弃且部分机型 Keyset 损坏。
    implementation(libs.tink.android)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)

    // 只进测试包，不进 app-debug.apk。用来在模拟器上铺开有课的页面。
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.uiautomator)

    // Compose UI 测试（#361）：关于页状态与更新对话框。manifest 只进 debug 变体。
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// 平台适配器单测（:app:testDebugUnitTest）：只用 JUnit4，不引入 Robolectric ——
// 这些契约（渠道常量 / Cookie 清理集合 / JS 转义）本来就该是纯 Kotlin，能在 JVM 上跑。
tasks.withType<Test>().configureEach {
    testLogging {
        events("passed", "skipped", "failed")
    }
}
