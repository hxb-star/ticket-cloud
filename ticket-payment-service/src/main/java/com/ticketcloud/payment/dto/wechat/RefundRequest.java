package com.ticketcloud.payment.dto.wechat;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 微信支付 APIv3 申请退款请求（POST /v3/refund/domestic/refunds）。
 *
 * 只支持全额退款，因此 refund 与 total 始终相等。
 * out_refund_no 由 paymentNo 派生，作为退款的幂等键：重复请求微信不会重复退款。
 */
public class RefundRequest {

    @JsonProperty("out_trade_no")
    private String outTradeNo;
    @JsonProperty("out_refund_no")
    private String outRefundNo;
    private String reason;
    private Amount amount;

    public static class Amount {
        private int refund;
        private int total;
        private String currency = "CNY";

        public Amount() {}

        public Amount(int refund, int total, String currency) {
            this.refund = refund;
            this.total = total;
            this.currency = currency;
        }

        public int getRefund() { return refund; }
        public void setRefund(int refund) { this.refund = refund; }
        public int getTotal() { return total; }
        public void setTotal(int total) { this.total = total; }
        public String getCurrency() { return currency; }
        public void setCurrency(String currency) { this.currency = currency; }
    }

    public RefundRequest() {}

    public RefundRequest(String outTradeNo, String outRefundNo, String reason,
                         int refundFen, int totalFen) {
        this.outTradeNo = outTradeNo;
        this.outRefundNo = outRefundNo;
        this.reason = reason;
        this.amount = new Amount(refundFen, totalFen, "CNY");
    }

    public String getOutTradeNo() { return outTradeNo; }
    public void setOutTradeNo(String outTradeNo) { this.outTradeNo = outTradeNo; }
    public String getOutRefundNo() { return outRefundNo; }
    public void setOutRefundNo(String outRefundNo) { this.outRefundNo = outRefundNo; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public Amount getAmount() { return amount; }
    public void setAmount(Amount amount) { this.amount = amount; }
}
