package com.ticketcloud.order.messaging;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 超时关单消息体。
 *
 * 带 expireAtEpochMilli 而不是只带 orderNo：定时消息是绝对时间戳，
 * 若因时钟偏差提前到达，消费端可以据此让位给扫表，避免提前关单。
 *
 * @JsonIgnoreProperties(ignoreUnknown = true) 作用是反序列化（JSON → Java）时忽略 JSON 中多出来的字段，而不是抛异常。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderTimeoutPayload(String orderNo, long expireAtEpochMilli) {
}
