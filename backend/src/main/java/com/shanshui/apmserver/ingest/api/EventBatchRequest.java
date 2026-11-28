package com.shanshui.apmserver.ingest.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = false)
public record EventBatchRequest(String requestId, List<EventEnvelope> events,
                                /** HTTP 接收器测得的每个原始事件字节数，不来自客户端字段。 */
                                @JsonIgnore List<Long> eventBytes,
                                /** HTTP 接收器测得的各 ANR 调度分区原始字节数。 */
                                @JsonIgnore List<Long> dispatchTimelineBytes) {
    /** 内部构造的批次没有原始线上字节数。 */
    public EventBatchRequest(String requestId, List<EventEnvelope> events) {
        this(requestId, events, null, null);
    }

    /** 沿用已有带原始事件计量结果的构造方式。 */
    public EventBatchRequest(String requestId, List<EventEnvelope> events, List<Long> eventBytes) {
        this(requestId, events, eventBytes, null);
    }
}
