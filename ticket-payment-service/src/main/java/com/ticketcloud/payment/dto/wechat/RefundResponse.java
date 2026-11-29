package com.ticketcloud.payment.dto.wechat;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 微信退款申请/查询响应。
 *
 * status：SUCCESS 退款成功 / PROCESSING 处理中 / CLOSED 已关闭 / ABNORMAL 异常。
 * 真实微信的同步响应常为 PROCESSING，需要靠主动查退款单收尾；
 * mock 网关直接返回 SUCCESS。
 */
public class RefundResponse {

    @JsonProperty("refund_id")
    private String refundId;
    @JsonProperty("out_refund_no")
    private String outRefundNo;
    private String status;
    private Amount amount;

    public static class Amount {
        private int total;
        private int refund;

        public int getTotal() { return total; }
        public void setTotal(int total) { this.total = total; }
        public int getRefund() { return refund; }
        public void setRefund(int refund) { this.refund = refund; }
    }

    public String getRefundId() { return refundId; }
    public void setRefundId(String refundId) { this.refundId = refundId; }
    public String getOutRefundNo() { return outRefundNo; }
    public void setOutRefundNo(String outRefundNo) { this.outRefundNo = outRefundNo; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Amount getAmount() { return amount; }
    public void setAmount(Amount amount) { this.amount = amount; }
}
