# Leak 与 KOOM 所需保留规则由各自发布制品提供，此探针不额外保留 KOOM 类。
# AndroidX 仪器运行器与测试 APK 共用目标进程中的 Kotlin 标准库；仅此验证应用保留它。
-keep class kotlin.** { *; }
-keep interface kotlin.** { *; }
