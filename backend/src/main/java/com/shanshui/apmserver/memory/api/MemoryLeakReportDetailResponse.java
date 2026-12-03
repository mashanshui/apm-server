package com.shanshui.apmserver.memory.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * 单份报告的公开元数据、引用链和 SDK 报告原文。
 * @param eventId 事件标识
 * @param occurredAt 发生时间
 * @param receivedAt 接收时间
 * @param packageName 应用包名
 * @param appVersion 应用版本
 * @param versionCode 版本号
 * @param anonymousDeviceId 匿名设备标识
 * @param processName 进程名
 * @param sessionId 会话标识
 * @param processId 进程实例标识；历史报告可能缺失
 * @param buildId 构建标识
 * @param environment 环境
 * @param channel 渠道
 * @param deviceModel 设备型号
 * @param scene 页面或场景
 * @param manufacturer 厂商
 * @param sdkInt Android SDK 版本
 * @param dumpReason 抓取原因
 * @param paths 已解析的引用链
 * @param report 保留未知字段的报告原文
 */
public record MemoryLeakReportDetailResponse(UUID eventId, Instant occurredAt, Instant receivedAt,
                                            String packageName, String appVersion, Long versionCode,
                                            String anonymousDeviceId, String processName, String sessionId, String processId,
                                            String buildId, String environment, String channel, String deviceModel,
                                            String scene, String manufacturer, Integer sdkInt, String dumpReason,
                                            List<MemoryLeakReportPath> paths, JsonNode report) {
}
