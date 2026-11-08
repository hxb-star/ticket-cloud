package com.ticketcloud.order.messaging;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 超时关单消息体。
 *
 * 带 expireAtEpochMilli 而不是只带 orderNo：定时消息是绝对时间戳，
 * 若因时钟偏差提前到达，消费端可以据此让位给扫表，避免提前关单。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderTimeoutPayload(String orderNo, long expireAtEpochMilli) {
}
