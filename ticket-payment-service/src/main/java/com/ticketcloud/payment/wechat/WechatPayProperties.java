package com.ticketcloud.payment.wechat;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;

@RefreshScope
@ConfigurationProperties(prefix = "ticket.wechatpay")
public class WechatPayProperties {

    /** mock | real */
    private String mode = "real";
    private String appId;
    private String mchId;
    private String merchantSerialNumber;
    private String platformSerialNumber = "";
    private String apiV3Key;
    private String notifyUrl;
    private String baseUrl = "https://api.mch.weixin.qq.com";
    private String merchantPrivateKeyPath;
    private String platformPublicKeyPath;
    private String keyDir = "logs/mock-wechatpay";
    private long reconcileIntervalMs = 30000;
    private long reconcileDelaySeconds = 30;
    private int prepayReuseMinutes = 120;

    public boolean isMock() {
        return "mock".equalsIgnoreCase(mode);
    }

    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }
    public String getAppId() { return appId; }
    public void setAppId(String appId) { this.appId = appId; }
    public String getMchId() { return mchId; }
    public void setMchId(String mchId) { this.mchId = mchId; }
    public String getMerchantSerialNumber() { return merchantSerialNumber; }
    public void setMerchantSerialNumber(String merchantSerialNumber) { this.merchantSerialNumber = merchantSerialNumber; }
    public String getPlatformSerialNumber() { return platformSerialNumber; }
    public void setPlatformSerialNumber(String platformSerialNumber) { this.platformSerialNumber = platformSerialNumber; }
    public String getApiV3Key() { return apiV3Key; }
    public void setApiV3Key(String apiV3Key) { this.apiV3Key = apiV3Key; }
    public String getNotifyUrl() { return notifyUrl; }
    public void setNotifyUrl(String notifyUrl) { this.notifyUrl = notifyUrl; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getMerchantPrivateKeyPath() { return merchantPrivateKeyPath; }
    public void setMerchantPrivateKeyPath(String merchantPrivateKeyPath) { this.merchantPrivateKeyPath = merchantPrivateKeyPath; }
    public String getPlatformPublicKeyPath() { return platformPublicKeyPath; }
    public void setPlatformPublicKeyPath(String platformPublicKeyPath) { this.platformPublicKeyPath = platformPublicKeyPath; }
    public String getKeyDir() { return keyDir; }
    public void setKeyDir(String keyDir) { this.keyDir = keyDir; }
    public long getReconcileIntervalMs() { return reconcileIntervalMs; }
    public void setReconcileIntervalMs(long reconcileIntervalMs) { this.reconcileIntervalMs = reconcileIntervalMs; }
    public long getReconcileDelaySeconds() { return reconcileDelaySeconds; }
    public void setReconcileDelaySeconds(long reconcileDelaySeconds) { this.reconcileDelaySeconds = reconcileDelaySeconds; }
    public int getPrepayReuseMinutes() { return prepayReuseMinutes; }
    public void setPrepayReuseMinutes(int prepayReuseMinutes) { this.prepayReuseMinutes = prepayReuseMinutes; }
}
