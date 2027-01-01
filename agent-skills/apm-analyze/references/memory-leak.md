# 内存泄漏
按 memory-leak-paths 中每条 GC Root 引用链检查强引用、对象生命周期、释放时机与 scene、processName、dumpReason。零路径报告只描述触发背景和材料不足，不能断言泄漏。
按需读 running-info、leak-objects、class-infos、threads，最后才读 raw-report。核对当前代码中的注册与解绑、异步回调或缓存持有者。不能仅凭对象数量认定根因。
