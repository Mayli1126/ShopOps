package com.shopops.common.event;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.shopops.common.persistence.BaseEntity;

/**
 * Consumer idempotency row (processed_events).
 */
@TableName("processed_events")
public class ProcessedEventEntity extends BaseEntity {
    private String eventId;
    private String consumerName;
    private java.time.LocalDateTime processedAt;

    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }
    public String getConsumerName() { return consumerName; }
    public void setConsumerName(String consumerName) { this.consumerName = consumerName; }
    public java.time.LocalDateTime getProcessedAt() { return processedAt; }
    public void setProcessedAt(java.time.LocalDateTime processedAt) { this.processedAt = processedAt; }
}
