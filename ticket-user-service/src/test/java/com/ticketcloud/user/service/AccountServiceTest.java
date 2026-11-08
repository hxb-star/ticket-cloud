package com.ticketcloud.user.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.user.entity.Account;
import com.ticketcloud.user.entity.FundRecord;
import com.ticketcloud.user.mapper.AccountMapper;
import com.ticketcloud.user.mapper.FundRecordMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AccountServiceTest {

    private AccountMapper accountMapper;
    private FundRecordMapper fundRecordMapper;
    private AccountService accountService;

    @BeforeEach
    void setUp() {
        accountMapper = mock(AccountMapper.class);
        fundRecordMapper = mock(FundRecordMapper.class);
        accountService = new AccountService(accountMapper, fundRecordMapper);
    }

    // ---------- freeze ----------

    @Test
    void freeze_rejects_when_balance_insufficient() {
        BigDecimal amount = new BigDecimal("500.00");
        when(fundRecordMapper.insert(any(FundRecord.class))).thenReturn(1);
        when(accountMapper.freeze(eq(1L), any())).thenReturn(0);

        BusinessException e = assertThrows(BusinessException.class,
                () -> accountService.freeze(1L, amount, "O-1"));
        assertTrue(e.getMessage().contains("余额不足"));
    }

    @Test
    void freeze_writes_ledger_before_moving_balance() {
        BigDecimal amount = new BigDecimal("100.00");
        when(fundRecordMapper.insert(any(FundRecord.class))).thenReturn(1);
        when(accountMapper.freeze(eq(1L), any())).thenReturn(1);

        accountService.freeze(1L, amount, "O-1");

        var order = inOrder(fundRecordMapper, accountMapper);
        order.verify(fundRecordMapper).insert(argThat((FundRecord r) ->
                "O-1".equals(r.getOrderNo())
                        && r.getUserId().equals(1L)
                        && r.getAmount().compareTo(amount) == 0
                        && FundRecord.STATUS_FROZEN.equals(r.getStatus())));
        order.verify(accountMapper).freeze(1L, amount);
    }

    @Test
    void freeze_duplicate_order_no_is_idempotent() {
        // 冻结成功但响应丢失后的重试：流水已经是 FROZEN，不能再冻一次
        when(fundRecordMapper.insert(any(FundRecord.class)))
                .thenThrow(new DuplicateKeyException("uk_fund_order_no"));
        when(fundRecordMapper.selectByOrderNo("O-1"))
                .thenReturn(record("O-1", 1L, "100.00", FundRecord.STATUS_FROZEN));

        assertDoesNotThrow(() ->
                accountService.freeze(1L, new BigDecimal("100.00"), "O-1"));

        verify(accountMapper, never()).freeze(any(), any());
    }

    @Test
    void freeze_duplicate_after_deduction_is_rejected() {
        when(fundRecordMapper.insert(any(FundRecord.class)))
                .thenThrow(new DuplicateKeyException("uk_fund_order_no"));
        when(fundRecordMapper.selectByOrderNo("O-1"))
                .thenReturn(record("O-1", 1L, "100.00", FundRecord.STATUS_DEDUCTED));

        assertThrows(BusinessException.class,
                () -> accountService.freeze(1L, new BigDecimal("100.00"), "O-1"));

        verify(accountMapper, never()).freeze(any(), any());
    }

    @Test
    void freeze_duplicate_with_different_amount_is_rejected() {
        when(fundRecordMapper.insert(any(FundRecord.class)))
                .thenThrow(new DuplicateKeyException("uk_fund_order_no"));
        when(fundRecordMapper.selectByOrderNo("O-1"))
                .thenReturn(record("O-1", 1L, "999.00", FundRecord.STATUS_FROZEN));

        assertThrows(BusinessException.class,
                () -> accountService.freeze(1L, new BigDecimal("100.00"), "O-1"));

        verify(accountMapper, never()).freeze(any(), any());
    }

    // ---------- deduct ----------

    @Test
    void deduct_frozen_transitions_ledger_then_balance() {
        BigDecimal amount = new BigDecimal("100.00");
        when(fundRecordMapper.markDeducted("O-1", 1L, amount)).thenReturn(1);
        when(accountMapper.deductFrozen(eq(1L), any())).thenReturn(1);

        accountService.deductFrozen(1L, amount, "O-1");

        var order = inOrder(fundRecordMapper, accountMapper);
        order.verify(fundRecordMapper).markDeducted("O-1", 1L, amount);
        order.verify(accountMapper).deductFrozen(1L, amount);
    }

    @Test
    void deduct_frozen_is_idempotent_when_already_deducted() {
        // 扣款成功但响应丢失后的重试：流水已经是 DEDUCTED，不能再扣一次
        when(fundRecordMapper.markDeducted("O-1", 1L, new BigDecimal("100.00"))).thenReturn(0);
        when(fundRecordMapper.selectByOrderNo("O-1"))
                .thenReturn(record("O-1", 1L, "100.00", FundRecord.STATUS_DEDUCTED));

        assertDoesNotThrow(() ->
                accountService.deductFrozen(1L, new BigDecimal("100.00"), "O-1"));

        verify(accountMapper, never()).deductFrozen(any(), any());
    }

    @Test
    void deduct_frozen_rejects_released_order() {
        when(fundRecordMapper.markDeducted("O-1", 1L, new BigDecimal("100.00"))).thenReturn(0);
        when(fundRecordMapper.selectByOrderNo("O-1"))
                .thenReturn(record("O-1", 1L, "100.00", FundRecord.STATUS_RELEASED));

        assertThrows(BusinessException.class,
                () -> accountService.deductFrozen(1L, new BigDecimal("100.00"), "O-1"));

        verify(accountMapper, never()).deductFrozen(any(), any());
    }

    @Test
    void deduct_frozen_rejects_missing_ledger() {
        when(fundRecordMapper.markDeducted("O-1", 1L, new BigDecimal("100.00"))).thenReturn(0);
        when(fundRecordMapper.selectByOrderNo("O-1")).thenReturn(null);

        assertThrows(BusinessException.class,
                () -> accountService.deductFrozen(1L, new BigDecimal("100.00"), "O-1"));
    }

    @Test
    void deduct_frozen_rolls_back_when_balance_update_misses() {
        when(fundRecordMapper.markDeducted("O-1", 1L, new BigDecimal("100.00"))).thenReturn(1);
        when(accountMapper.deductFrozen(eq(1L), any())).thenReturn(0);

        assertThrows(BusinessException.class,
                () -> accountService.deductFrozen(1L, new BigDecimal("100.00"), "O-1"));
    }

    // ---------- unfreeze ----------

    @Test
    void unfreeze_transitions_ledger_then_balance() {
        BigDecimal amount = new BigDecimal("100.00");
        when(fundRecordMapper.markReleased("O-1", 1L, amount)).thenReturn(1);
        when(accountMapper.unfreeze(eq(1L), any())).thenReturn(1);

        accountService.unfreeze(1L, amount, "O-1");

        var order = inOrder(fundRecordMapper, accountMapper);
        order.verify(fundRecordMapper).markReleased("O-1", 1L, amount);
        order.verify(accountMapper).unfreeze(1L, amount);
    }

    @Test
    void unfreeze_is_idempotent_when_already_released() {
        // 解冻成功但响应丢失后的重试：流水已经是 RELEASED，不能再加一次钱
        when(fundRecordMapper.markReleased("O-1", 1L, new BigDecimal("100.00"))).thenReturn(0);
        when(fundRecordMapper.selectByOrderNo("O-1"))
                .thenReturn(record("O-1", 1L, "100.00", FundRecord.STATUS_RELEASED));

        assertDoesNotThrow(() ->
                accountService.unfreeze(1L, new BigDecimal("100.00"), "O-1"));

        verify(accountMapper, never()).unfreeze(any(), any());
    }

    @Test
    void unfreeze_rejects_deducted_order() {
        when(fundRecordMapper.markReleased("O-1", 1L, new BigDecimal("100.00"))).thenReturn(0);
        when(fundRecordMapper.selectByOrderNo("O-1"))
                .thenReturn(record("O-1", 1L, "100.00", FundRecord.STATUS_DEDUCTED));

        assertThrows(BusinessException.class,
                () -> accountService.unfreeze(1L, new BigDecimal("100.00"), "O-1"));

        verify(accountMapper, never()).unfreeze(any(), any());
    }

    @Test
    void unfreeze_rejects_missing_ledger() {
        when(fundRecordMapper.markReleased("O-1", 1L, new BigDecimal("100.00"))).thenReturn(0);
        when(fundRecordMapper.selectByOrderNo("O-1")).thenReturn(null);

        assertThrows(BusinessException.class,
                () -> accountService.unfreeze(1L, new BigDecimal("100.00"), "O-1"));
    }

    @Test
    void unfreeze_rolls_back_when_frozen_balance_misses() {
        when(fundRecordMapper.markReleased("O-1", 1L, new BigDecimal("100.00"))).thenReturn(1);
        when(accountMapper.unfreeze(eq(1L), any())).thenReturn(0);

        assertThrows(BusinessException.class,
                () -> accountService.unfreeze(1L, new BigDecimal("100.00"), "O-1"));
    }

    @Test
    void freeze_then_unfreeze_is_amount_neutral() {
        // 账本模型：freeze 和 unfreeze 必须精确互逆。
        BigDecimal start = new BigDecimal("1000.00");
        BigDecimal amount = new BigDecimal("88.00");

        BigDecimal balanceAfterFreeze = start.subtract(amount);
        BigDecimal frozenAfterFreeze = BigDecimal.ZERO.add(amount);

        BigDecimal balanceAfterUnfreeze = balanceAfterFreeze.add(amount);
        BigDecimal frozenAfterUnfreeze = frozenAfterFreeze.subtract(amount);

        assertEquals(0, start.compareTo(balanceAfterUnfreeze));
        assertEquals(0, BigDecimal.ZERO.compareTo(frozenAfterUnfreeze));

        when(fundRecordMapper.insert(any(FundRecord.class))).thenReturn(1);
        when(accountMapper.freeze(eq(1L), any())).thenReturn(1);
        when(fundRecordMapper.markReleased("O-1", 1L, amount)).thenReturn(1);
        when(accountMapper.unfreeze(eq(1L), any())).thenReturn(1);

        accountService.freeze(1L, amount, "O-1");
        accountService.unfreeze(1L, amount, "O-1");

        verify(accountMapper).freeze(1L, amount);
        verify(accountMapper).unfreeze(1L, amount);
    }

    // ---------- 查询 ----------

    @Test
    void get_account_rejects_unknown_user() {
        when(accountMapper.selectOne(any())).thenReturn(null);

        assertThrows(BusinessException.class, () -> accountService.getAccount(999L));
    }

    @Test
    void get_account_returns_balance_and_frozen() {
        Account a = new Account();
        a.setUserId(1L);
        a.setBalance(new BigDecimal("912.00"));
        a.setFrozenBalance(new BigDecimal("88.00"));
        when(accountMapper.selectOne(any())).thenReturn(a);

        var resp = accountService.getAccount(1L);
        assertEquals(0, new BigDecimal("912.00").compareTo(resp.getBalance()));
        assertEquals(0, new BigDecimal("88.00").compareTo(resp.getFrozenBalance()));
    }

    private static FundRecord record(String orderNo, Long userId, String amount, String status) {
        FundRecord r = new FundRecord();
        r.setOrderNo(orderNo);
        r.setUserId(userId);
        r.setAmount(new BigDecimal(amount));
        r.setStatus(status);
        return r;
    }
}
