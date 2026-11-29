package com.ticketcloud.payment.dto;

import java.time.LocalDateTime;

public class PrepayResponse {

    private String paymentNo;
    private String codeUrl;
    private LocalDateTime expiresAt;
    private boolean mock;

    public PrepayResponse() {}

    public PrepayResponse(String paymentNo, String codeUrl, LocalDateTime expiresAt, boolean mock) {
        this.paymentNo = paymentNo;
        this.codeUrl = codeUrl;
        this.expiresAt = expiresAt;
        this.mock = mock;
    }

    public String getPaymentNo() { return paymentNo; }
    public void setPaymentNo(String paymentNo) { this.paymentNo = paymentNo; }
    public String getCodeUrl() { return codeUrl; }
    public void setCodeUrl(String codeUrl) { this.codeUrl = codeUrl; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public void setExpiresAt(LocalDateTime expiresAt) { this.expiresAt = expiresAt; }
    public boolean isMock() { return mock; }
    public void setMock(boolean mock) { this.mock = mock; }
}
