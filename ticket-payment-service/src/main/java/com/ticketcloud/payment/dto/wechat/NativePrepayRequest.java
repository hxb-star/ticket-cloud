package com.ticketcloud.payment.dto.wechat;

import com.fasterxml.jackson.annotation.JsonProperty;

public class NativePrepayRequest {

    private String appid;
    private String mchid;
    private String description;
    @JsonProperty("out_trade_no")
    private String outTradeNo;
    @JsonProperty("time_expire")
    private String timeExpire;
    @JsonProperty("notify_url")
    private String notifyUrl;
    private Amount amount;
    private String attach;

    public static class Amount {
        private int total;
        private String currency = "CNY";

        public Amount() {}
        public Amount(int total, String currency) {
            this.total = total;
            this.currency = currency;
        }

        public int getTotal() { return total; }
        public void setTotal(int total) { this.total = total; }
        public String getCurrency() { return currency; }
        public void setCurrency(String currency) { this.currency = currency; }
    }

    public NativePrepayRequest() {}

    public NativePrepayRequest(String appid, String mchid, String description, String outTradeNo,
                               String timeExpire, String notifyUrl, int totalFen, String attach) {
        this.appid = appid;
        this.mchid = mchid;
        this.description = description;
        this.outTradeNo = outTradeNo;
        this.timeExpire = timeExpire;
        this.notifyUrl = notifyUrl;
        this.amount = new Amount(totalFen, "CNY");
        this.attach = attach;
    }

    public String getAppid() { return appid; }
    public void setAppid(String appid) { this.appid = appid; }
    public String getMchid() { return mchid; }
    public void setMchid(String mchid) { this.mchid = mchid; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getOutTradeNo() { return outTradeNo; }
    public void setOutTradeNo(String outTradeNo) { this.outTradeNo = outTradeNo; }
    public String getTimeExpire() { return timeExpire; }
    public void setTimeExpire(String timeExpire) { this.timeExpire = timeExpire; }
    public String getNotifyUrl() { return notifyUrl; }
    public void setNotifyUrl(String notifyUrl) { this.notifyUrl = notifyUrl; }
    public Amount getAmount() { return amount; }
    public void setAmount(Amount amount) { this.amount = amount; }
    public String getAttach() { return attach; }
    public void setAttach(String attach) { this.attach = attach; }
}
