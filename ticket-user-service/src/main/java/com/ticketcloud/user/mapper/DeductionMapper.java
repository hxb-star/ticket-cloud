package com.ticketcloud.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.user.entity.Deduction;
import org.apache.ibatis.annotations.Mapper;

/**
 * 历史扣款流水。
 *
 * @deprecated 新代码使用 {@link FundRecordMapper}；本表只做历史归档，不再写入。
 */
@Deprecated
@Mapper
public interface DeductionMapper extends BaseMapper<Deduction> {
}
