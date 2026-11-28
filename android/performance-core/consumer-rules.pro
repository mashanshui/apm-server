# Core 全类保留规则由根构建按模块字节码生成并合入消费者规则，不声明额外业务反射规则。

# 仪器测试跨 APK 直接访问 LooperMonitor 及其 Companion。
-keep class com.shanshui.performance.LooperMonitor { *; }
-keep class com.shanshui.performance.LooperMonitor$Companion { *; }
