# ANR
对照 anr-main-stack 的主线程原始和还原栈、队首消息时间差、前后台状态、cgroup 和可选 anr-info。区分锁等待、同步 Binder、磁盘访问及调度饥饿。
按需读 trace 并核对 traceJava 与持锁线程，再用 dispatch-timeline 验证消息先后。可补充 logcat、threads、memory、fd、process。注意采集时差和裁剪，单次快照不能证明阻塞持续时间。
