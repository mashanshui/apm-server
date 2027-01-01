# 致命崩溃
JVM 先沿 crash-stack 的异常链定位首次业务触发点，区分 raw_chain 和 retrace_text，核对 mapping 版本及内联候选。pending 或 failed 时保留原始位置和混淆局限。

Native 从 native-stack 的信号、寄存器、ABI、模块与物理帧起步。按 nativeFrameCounts 及逐帧 resolution.status、reason 区分已还原和未知帧。仅在有 native-java-stack 时关联 Java 调用，核对 JNI 边界、对象生命周期和当前 C/C++ 实现。按需读 aux-threads。不可从未符号化地址猜测源码行。

两类事件可按需读 logcat、threads、memory、fd、process。证据不足时用 INSUFFICIENT_EVIDENCE，禁止盲改。
