package com.ticketcloud.payment.dto.wechat;

import com.fasterxml.jackson.annotation.JsonProperty;

public class WechatTransaction {

    private String appid;
    private String mchid;
    @JsonProperty("out_trade_no")
    private String outTradeNo;
    @JsonProperty("transaction_id")
    private String transactionId;
    @JsonProperty("trade_type")
    private String tradeType;
    @JsonProperty("trade_state")
    private String tradeState;
    @JsonProperty("trade_state_desc")
    private String tradeStateDesc;
    @JsonProperty("success_time")
    private String successTime;
    private Amount amount;
    private Payer payer;

    public static class Amount {
        private int total;
        @JsonProperty("payer_total")
        private Integer payerTotal;
        private String currency;

        public Amount() {}
        public Amount(int total, String currency) {
            this.total = total;
            this.currency = currency;
        }

        public int getTotal() { return total; }
        public void setTotal(int total) { this.total = total; }
        public Integer getPayerTotal() { return payerTotal; }
        public void setPayerTotal(Integer payerTotal) { this.payerTotal = payerTotal; }
        public String getCurrency() { return currency; }
        public void setCurrency(String currency) { this.currency = currency; }
    }

    public static class Payer {
        private String openid;

        public Payer() {}
        public Payer(String openid) { this.openid = openid; }

        public String getOpenid() { return openid; }
        public void setOpenid(String openid) { this.openid = openid; }
    }

    public String getAppid() { return appid; }
    public void setAppid(String appid) { this.appid = appid; }
    public String getMchid() { return mchid; }
    public void setMchid(String mchid) { this.mchid = mchid; }
    public String getOutTradeNo() { return outTradeNo; }
    public void setOutTradeNo(String outTradeNo) { this.outTradeNo = outTradeNo; }
    public String getTransactionId() { return transactionId; }
    public void setTransactionId(String transactionId) { this.transactionId = transactionId; }
    public String getTradeType() { return tradeType; }
    public void setTradeType(String tradeType) { this.tradeType = tradeType; }
    public String getTradeState() { return tradeState; }
    public void setTradeState(String tradeState) { this.tradeState = tradeState; }
    public String getTradeStateDesc() { return tradeStateDesc; }
    public void setTradeStateDesc(String tradeStateDesc) { this.tradeStateDesc = tradeStateDesc; }
    public String getSuccessTime() { return successTime; }
    public void setSuccessTime(String successTime) { this.successTime = successTime; }
    public Amount getAmount() { return amount; }
    public void setAmount(Amount amount) { this.amount = amount; }
    public Payer getPayer() { return payer; }
    public void setPayer(Payer payer) { this.payer = payer; }
}
