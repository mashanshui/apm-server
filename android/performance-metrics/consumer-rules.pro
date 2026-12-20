# FPS 与内存 DTO/队列字段属于本地和服务端协议，保留字段名和泛型信息。
-keepattributes Signature,*Annotation*,SourceFile,LineNumberTable

# Gson 通过反射读取本地 FPS 快照与队列。R8 full mode 需要保留 DTO 本身，
# 才能保留 records 的 List<FpsAggregateRecord> 签名及稳定磁盘字段名。
-keep class com.shanshui.performance.fps.FpsCurrentFile { *; }
-keep class com.shanshui.performance.fps.FpsAggregateRecord { *; }
-keep class com.shanshui.performance.fps.FpsQueuedRecord { *; }

-keepclassmembers class com.shanshui.performance.network.** {
    <fields>;
}

# 挂起持久化结构、原始纳秒和互斥事件信封。
-keep class com.shanshui.performance.fps.SuspensionDiskRecord { *; }
-keep class com.shanshui.performance.fps.SuspensionSnapshot { *; }
-keep class com.shanshui.performance.network.FpsMetricEvent { *; }
-keep class com.shanshui.performance.network.SuspensionPayload { *; }
# Gson 通过字段注解实例化严格的错误标志解析器。
-keep class com.shanshui.performance.network.MetricRetryFlag { *; }
