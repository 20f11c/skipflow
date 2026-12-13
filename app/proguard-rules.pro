# R8 混淆规则
#
# 现状：项目里**没有**通过类名反射实例化的类（旧的 OCR / Shizuku 模块已移除），
# 所以不需要为了反射而 keep 具体业务类。
#
# 但仍保留下面几组规则，原因是它们在 Android 上属于「框架按名字找类」：
# 缺了这些规则，release 包会在运行时才崩，而且崩溃点往往看不出来是混淆导致的。

# ---- 四大组件 ----
# Manifest 里声明的名字不会被 R8 改写（AGP 自动处理），
# 但显式 keep 一层更稳：无障碍服务由系统按名字绑定，改名会导致服务连不上。
-keep class com.skipflow.app.accessibility.AutoPlayAccessibilityService { *; }
-keep class com.skipflow.app.accessibility.KeepAliveService { *; }

# ---- Compose ----
# Compose 的 @Composable 会生成大量合成方法，R8 优化可能破坏其调用约定。
# AGP + Compose 库自带一份规则，这里只补一条保险：
-keepclassmembers class **.ComposableSingletons$* { *; }

# ---- Kotlin 协程 ----
# 协程状态机的 Continuation 类名参与栈帧恢复，裁掉会得到难以理解的崩溃。
-keepclassmembernames class kotlinx.coroutines.** { volatile <fields>; }
-dontwarn kotlinx.coroutines.**

# ---- 规则模型 ----
# RuleSpec / RulePackage 等是纯数据类，字段名用于日志与调试输出。
# 混淆后字段名变成 a/b/c，排查规则问题时看不懂，代价只是包体略大。
-keepclassmembers class com.skipflow.app.rules.RuleSpec { <fields>; }
-keepclassmembers class com.skipflow.app.rules.RulePackage { <fields>; }
-keepclassmembers class com.skipflow.app.rules.RuleSwitch { <fields>; }

# ---- 保留行号 ----
# 崩溃栈里没有行号等于没法定位。这两个选项不增加包体风险，只是让混淆后的
# 堆栈能映射回源码位置。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ---- 通用警告抑制 ----
# 这些库声明了可选依赖，缺失时 R8 会报 warning 但不影响运行。
-dontwarn org.jetbrains.annotations.**
