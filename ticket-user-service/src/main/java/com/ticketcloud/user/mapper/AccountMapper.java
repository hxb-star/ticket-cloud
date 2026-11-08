package com.ticketcloud.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.user.entity.Account;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

@Mapper
public interface AccountMapper extends BaseMapper<Account> {

    /**
     * 冻结：可用余额转冻结余额。
     *
     * 用【条件 UPDATE】而不是「查出来判断再写回」——后者在并发下会超卖。
     * WHERE 里的 balance >= amount 是原子性的检查，返回 0 就代表余额不足，
     * 这是本方法唯一的「失败」信号，调用方必须判返回值。
     */
    @Update("UPDATE account SET balance = balance - #{amount}, " +
            "frozen_balance = frozen_balance + #{amount} " +
            "WHERE user_id = #{userId} AND balance >= #{amount}")
    int freeze(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    /**
     * 冻结转实扣（支付成功后调用）。冻结余额不足说明状态异常，返回 0。
     */
    @Update("UPDATE account SET frozen_balance = frozen_balance - #{amount} " +
            "WHERE user_id = #{userId} AND frozen_balance >= #{amount}")
    int deductFrozen(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    /**
     * 解冻（订单取消或超时关单时调用）。
     *
     * 幂等由 fund_record 的条件状态迁移保证；这里只负责余额变动。
     * 返回 0 说明冻结余额不足以覆盖这笔解冻，属于状态异常。
     */
    @Update("UPDATE account SET frozen_balance = frozen_balance - #{amount}, " +
            "balance = balance + #{amount} " +
            "WHERE user_id = #{userId} AND frozen_balance >= #{amount}")
    int unfreeze(@Param("userId") Long userId, @Param("amount") BigDecimal amount);
}
