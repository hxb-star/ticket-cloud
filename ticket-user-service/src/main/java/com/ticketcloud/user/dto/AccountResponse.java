package com.ticketcloud.user.dto;

import java.math.BigDecimal;

public class AccountResponse {

    private Long userId;
    private BigDecimal balance;
    private BigDecimal frozenBalance;

    public AccountResponse() {}

    public AccountResponse(Long userId, BigDecimal balance, BigDecimal frozenBalance) {
        this.userId = userId;
        this.balance = balance;
        this.frozenBalance = frozenBalance;
    }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getBalance() { return balance; }
    public void setBalance(BigDecimal balance) { this.balance = balance; }
    public BigDecimal getFrozenBalance() { return frozenBalance; }
    public void setFrozenBalance(BigDecimal frozenBalance) { this.frozenBalance = frozenBalance; }
}
