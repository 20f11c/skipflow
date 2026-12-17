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
android {
    namespace = "com.skipflow.capture"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = "com.skipflow.capture"
        minSdk = 24
        targetSdk = 36
        versionCode = 8
        versionName = "1.3.1"
    }

    signingConfigs {
        /**
         * CI 固定调试签名。**和主 App 共用同一份密钥库**。
         *
         * 为什么必须显式配置：默认 debug 签名是每台机器各自生成的，
         * GitHub runner 每次都是新机器 —— 采集器之前没配这个，
         * 于是 1.3.0 → 1.3.1 签名不一致，更新时必须先卸载（数据全清）。
         * 这里从仓库 Secret 解出的固定密钥库路径（CI_KEYSTORE_PATH）读取；
         * 本地没有这个环境变量时自动退回默认 debug 签名，不影响本地开发。
         */
        val ciKeystore = System.getenv("CI_KEYSTORE_PATH")
        if (ciKeystore != null && file(ciKeystore).exists()) {
            create("ci") {
                storeFile = file(ciKeystore)
                storePassword = System.getenv("CI_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("CI_KEY_ALIAS")
                keyPassword = System.getenv("CI_KEY_PASSWORD") ?: System.getenv("CI_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // CI 上换成固定签名，新包可以直接覆盖旧包，不用卸载
            signingConfigs.findByName("ci")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = false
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
}
