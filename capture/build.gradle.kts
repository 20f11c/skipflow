import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

/**
 * 无障碍数据采集器。
 *
 * 独立 App，只做一件事：把前台应用的节点树抓下来存成 JSONL，
 * 供离线分析（写规则、找特征）。不参与 SkipFlow 的自动化逻辑。
 *
 * 为什么独立：采集时只关心「当前屏幕有什么」，不需要 SkipFlow 的规则引擎；
 * 而且它的输出量比 SkipFlow 的日志大得多，混在一起不好管理。
 */
val captureKeystoreProps = Properties().apply {
    val f = rootProject.file("capture-keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.skipflow.capture"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = "com.skipflow.capture"
        minSdk = 24
        targetSdk = 36
        versionCode = 16
        versionName = "1.3.9"
    }

    signingConfigs {
        /**
         * 采集器专用固定签名。**不复用主 App 的正式版/调试版密钥**。
         *
         * 为什么必须显式配置：默认 debug 签名是每台机器各自生成的，
         * GitHub runner 每次都是新机器 —— 采集器之前没配这个，
         * 于是 1.3.0 → 1.3.1 签名不一致，更新时必须先卸载（数据全清）。
         * 这里只读取采集器自己的 CAPTURE_KEYSTORE_PATH（由 CI 的
         * CAPTURE_KEYSTORE_* Secret 解出），或本地 capture-keystore.properties；
         * 本地没有时退回默认 debug 签名，不影响开发。
         */
        val captureKeystore = System.getenv("CAPTURE_KEYSTORE_PATH")
        when {
            captureKeystoreProps.getProperty("storeFile") != null -> create("capture") {
                storeFile = rootProject.file(captureKeystoreProps.getProperty("storeFile"))
                storePassword = captureKeystoreProps.getProperty("storePassword")
                keyAlias = captureKeystoreProps.getProperty("keyAlias")
                keyPassword = captureKeystoreProps.getProperty("keyPassword")
            }
            captureKeystore != null && file(captureKeystore).exists() -> create("capture") {
                storeFile = file(captureKeystore)
                storePassword = System.getenv("CAPTURE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("CAPTURE_KEY_ALIAS")
                keyPassword = System.getenv("CAPTURE_KEY_PASSWORD")
                    ?: System.getenv("CAPTURE_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // 采集器专用固定签名：新包可以直接覆盖旧包，不用卸载
            signingConfigs.findByName("capture")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("capture")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // AGP 9 / Kotlin 2.5：kotlinOptions 已废弃，改用 compilerOptions DSL
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // 采集器共用主 App 打包的规则资产，不另存一份副本，避免规则更新后两处漂移。
    sourceSets["main"].assets.srcDir("../app/src/main/assets")
}

dependencies {
    implementation(project(":core:rules"))
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")

    testImplementation("junit:junit:4.13.2")
}
