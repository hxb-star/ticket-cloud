package com.ticketcloud.user.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.user.dto.AccountResponse;
import com.ticketcloud.user.entity.Account;
import com.ticketcloud.user.entity.FundRecord;
import com.ticketcloud.user.mapper.AccountMapper;
import com.ticketcloud.user.mapper.FundRecordMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/**
 * 账户余额与资金流水。
 *
 * 一笔订单对应一行 fund_record，状态机是 FROZEN → DEDUCTED / RELEASED：
 * - freeze：下单时冻结；
 * - deductFrozen：支付成功后实扣；
 * - unfreeze：取消或超时关单时解冻退回。
 *
 * 幂等键是 order_no 唯一索引。判断「是否已经处理过」只信条件 UPDATE 的影响行数，
 * 不做「先查后写」——后者在并发下会重复动账。
 *
 * 三个方法都标 @Transactional：流水状态和余额变动必须同生共死。
 * freeze/unfreeze 不再是单条 UPDATE，不能再按旧实现那样省掉事务。
 */
@Service
public class AccountService {

    private final AccountMapper accountMapper;
    private final FundRecordMapper fundRecordMapper;

    public AccountService(AccountMapper accountMapper, FundRecordMapper fundRecordMapper) {
        this.accountMapper = accountMapper;
        this.fundRecordMapper = fundRecordMapper;
    }

    /**
     * 冻结：可用余额 → 冻结余额。下单时调用。
     *
     * 先插流水、后动余额：唯一键冲突是「这次冻结是否已经发生过」的唯一可靠判据。
     * 余额不足导致事务回滚时，刚插入的流水会一并撤销，不会留下「有流水没冻结」的脏数据。
     */
    @Transactional
    public void freeze(Long userId, BigDecimal amount, String orderNo) {
        FundRecord record = new FundRecord();
        record.setOrderNo(orderNo);
        record.setUserId(userId);
        record.setAmount(amount);
        record.setStatus(FundRecord.STATUS_FROZEN);

        try {
            fundRecordMapper.insert(record);
        } catch (DuplicateKeyException e) {
            // 唯一键冲突 = 这次冻结已经成功过（典型场景：响应丢失后的重试）。
            // 校验用户、金额和状态，防止复用 orderNo 的异常调用被静默放过。
            FundRecord existing = requireRecord(orderNo);
            verifySame(existing, userId, amount);
            if (!FundRecord.STATUS_FROZEN.equals(existing.getStatus())) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR,
                        "资金流水状态异常，不能重复冻结");
            }
            return;
        }

        int rows = accountMapper.freeze(userId, amount);
        if (rows == 0) {
            throw new BusinessException(ResultCode.INSUFFICIENT_BALANCE, "余额不足");
        }
    }

    /**
     * 冻结转实扣。支付成功后调用，以 orderNo 为幂等键。
     *
     * 条件和顺序：先把流水从 FROZEN 置成 DEDUCTED，拿到影响行数才动余额。
     * 如果余额扣减失败，抛异常让事务把流水状态一起回滚 —— 否则下一次重试
     * 会被当成「已经扣过」直接返回成功，钱没扣但订单结算了。
     */
    @Transactional
    public void deductFrozen(Long userId, BigDecimal amount, String orderNo) {
        int rows = fundRecordMapper.markDeducted(orderNo, userId, amount);
        if (rows == 0) {
            FundRecord existing = requireRecord(orderNo);
            verifySame(existing, userId, amount);
            if (FundRecord.STATUS_DEDUCTED.equals(existing.getStatus())) {
                return;   // 扣款成功但响应丢失后的重试
            }
            if (FundRecord.STATUS_RELEASED.equals(existing.getStatus())) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR,
                        "订单已取消，不能扣款");
            }
            throw new BusinessException(ResultCode.SYSTEM_ERROR,
                    "扣款流水状态异常，请重试");
        }

        int accountRows = accountMapper.deductFrozen(userId, amount);
        if (accountRows == 0) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "冻结余额不足，订单状态异常");
        }
    }

    /**
     * 解冻：冻结余额 → 可用余额。订单取消或超时关单时调用。
     *
     * 幂等语义：重复调用时流水已经是 RELEASED，直接返回成功，不会重复加钱。
     * 这正是取消订单的补偿任务可以安全重试的前提。
     */
    @Transactional
    public void unfreeze(Long userId, BigDecimal amount, String orderNo) {
        int rows = fundRecordMapper.markReleased(orderNo, userId, amount);
        if (rows == 0) {
            FundRecord existing = requireRecord(orderNo);
            verifySame(existing, userId, amount);
            if (FundRecord.STATUS_RELEASED.equals(existing.getStatus())) {
                return;   // 解冻成功但响应丢失后的重试
            }
            if (FundRecord.STATUS_DEDUCTED.equals(existing.getStatus())) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR,
                        "订单已实扣，不能解冻");
            }
            throw new BusinessException(ResultCode.SYSTEM_ERROR,
                    "解冻流水状态异常，请重试");
        }

        int accountRows = accountMapper.unfreeze(userId, amount);
        if (accountRows == 0) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "冻结余额不足，无法解冻");
        }
    }

    public AccountResponse getAccount(Long userId) {
        Account account = accountMapper.selectOne(
                Wrappers.<Account>lambdaQuery().eq(Account::getUserId, userId));
        if (account == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "账户不存在");
        }
        return new AccountResponse(account.getUserId(), account.getBalance(), account.getFrozenBalance());
    }

    private FundRecord requireRecord(String orderNo) {
        FundRecord record = fundRecordMapper.selectByOrderNo(orderNo);
        if (record == null) {
            // 并发事务插入后又回滚时理论上不会走到这里；真出现说明状态异常
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "资金流水不存在，订单状态异常");
        }
        return record;
    }

    private void verifySame(FundRecord record, Long userId, BigDecimal amount) {
        if (!record.getUserId().equals(userId)
                || record.getAmount().compareTo(amount) != 0) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "同一订单的资金请求金额或用户不一致");
        }
    }
}
