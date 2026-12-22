import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

/**
 * 两条独立的版本线（正式版 / 调试版）。
 *
 * 之所以分开：调试版跟着日常改动走，每次改代码就 +1；正式版只在 dev 合并到 main
 * 决定发布时 +1。共用一套版本号会让「调试版发了 20 次」把正式版版本号也顶上去，
 * 发布时必须人为挑一个数字，容易乱。
 *
 * CI 读版本时也读这两个常量：
 * - debug release 的 skipflow-version/code 读 DEBUG_*（调试版更新器用）
 * - 正式版 release 的 tag 读 RELEASE_*（正式版更新器用）
 *
 * 发版规则：
 * - 改了代码、只在 dev 验证 → DEBUG_VERSION_CODE +1，必要时 DEBUG_VERSION_NAME +0.0.1
 * - dev 合并到 main 发布正式版 → RELEASE_VERSION_CODE +1，RELEASE_VERSION_NAME +0.0.1，
 *   并在 CHANGELOG.md 补对应版本段落
 */
val RELEASE_VERSION_NAME = "1.1.3"
val RELEASE_VERSION_CODE = 11
/**
 * 调试版版本线：干净的点分版本号，不带 debug 字样。
 *
 * 正式版与调试版用不同签名、不同包名（com.skipflow.app / com.skipflow.app.debug），
 * 装在一起不会冲突，所以版本号不需要靠 -debug 后缀区分 —— 那样只会让
 * 设置页和更新提示里的版本号又长又难看。两条线各自独立递增即可。
 */
val DEBUG_VERSION_NAME = "1.1.29"
val DEBUG_VERSION_CODE = 38

/**
 * 正式版签名配置。凭据放 `keystore.properties`（已 gitignore，**必须自行备份**：
 * 丢了就无法给已安装的用户发升级包，签名不一致会直接装不上）。
 * 文件不存在时 release 仍可编译，只是产出未签名包 —— 方便别人拉代码就能跑。
 */
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.skipflow.app"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = "com.skipflow.app"
        minSdk = 24
        targetSdk = 36
        // 默认用正式版版本；debug 版在下方 androidComponents 里覆盖成独立版本线。
        versionCode = RELEASE_VERSION_CODE
        versionName = RELEASE_VERSION_NAME
    }


    signingConfigs {
        /**
         * 正式签名：
         * - 本地：keystore.properties（不入库，自行备份）
         * - CI：RELEASE_KEYSTORE_PATH 由工作流从仓库 Secret 解出后注入
         */
        val releaseKeystore = System.getenv("RELEASE_KEYSTORE_PATH")
        when {
            keystoreProps.getProperty("storeFile") != null -> create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
            releaseKeystore != null && file(releaseKeystore).exists() -> create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
            }
        }
        /**
         * CI 固定调试签名。
         *
         * 默认的 debug 签名是每台机器各自生成的，GitHub runner 每次都是新机器，
         * 于是「装上—更新」永远报签名不一致，必须先卸载（数据全丢）。
         * 这里从仓库 Secret 解出一份固定的密钥库，路径由 CI_KEYSTORE_PATH 注入；
         * 本地没有这个环境变量时，自动退回默认 debug 签名，不影响本地开发。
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
            isMinifyEnabled = false
            // 与正式版彻底分开：包名和名字都带后缀，两个版本可以同时装在手机上，
            // 无障碍设置里也能一眼分清哪个是哪个。
            applicationIdSuffix = ".debug"
            // 版本号不带 debug 后缀：版本线由上方 applicationVariants 的
            // versionNameOverride 覆盖为 DEBUG_VERSION_NAME（干净的点分版本号）。
            // CI 上换成固定签名，新包可以直接覆盖旧包
            signingConfigs.findByName("ci")?.let { signingConfig = it }
        }
        release {
            // 生产形态：R8 混淆 + 资源压缩
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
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
        buildConfig = true
        compose = true
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module")
    }
}

/**
 * debug 版使用独立的版本线（干净版本号，不带 debug 后缀）。
 *
 * AGP 9 移除了旧的 applicationVariants API，改用 androidComponents。
 * 直接改写 variant 的 versionName / versionCode 为 DEBUG_*：
 * 正式版与调试版包名、签名都不同，可以共存，不需要靠后缀区分。
 */
androidComponents {
    onVariants { variant ->
        if (variant.buildType == "debug") {
            variant.outputs.forEach { output ->
                output.versionName.set(DEBUG_VERSION_NAME)
                output.versionCode.set(DEBUG_VERSION_CODE)
            }
        }
    }
}

dependencies {
    implementation(project(":core:rules"))
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.13.0")

    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material:material-icons-extended")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    // RuleParser 单测在本地 JVM 跑，需要使用真实 org.json 实现而非 Android stub
    testImplementation("org.json:json:20240303")
}
