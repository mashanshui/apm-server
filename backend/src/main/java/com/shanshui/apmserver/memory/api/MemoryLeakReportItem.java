package com.shanshui.apmserver.memory.api;

import java.time.Instant;
import java.util.UUID;

/**
 * 一份报告的列表标量字段。
 * @param eventId 事件标识
 * @param occurredAt 发生时间
 * @param appVersion 应用版本
 * @param versionCode 版本号
 * @param deviceModel 设备型号
 * @param manufacturer 厂商
 * @param sdkInt Android SDK 版本
 * @param scene 页面或场景
 * @param dumpReason 抓取原因
 * @param processName 进程名
 * @param anonymousDeviceId 匿名设备标识
 */
public record MemoryLeakReportItem(UUID eventId, Instant occurredAt, String appVersion, Long versionCode,
                                   String deviceModel, String manufacturer, Integer sdkInt, String scene,
                                   String dumpReason, String processName, String anonymousDeviceId) {
}
