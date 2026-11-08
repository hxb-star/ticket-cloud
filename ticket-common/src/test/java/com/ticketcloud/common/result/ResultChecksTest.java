package com.ticketcloud.common.result;

import com.ticketcloud.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ResultChecksTest {

    @Test
    void passes_through_data_on_success() {
        assertEquals("x", ResultChecks.value(Result.success("x")));
    }

    @Test
    void turns_409_into_seat_occupied() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> ResultChecks.check(Result.error(ResultCode.SEAT_OCCUPIED, "座位已被占用")));
        assertEquals(ResultCode.SEAT_OCCUPIED, e.getResultCode());
        assertEquals("座位已被占用", e.getMessage());
    }

    @Test
    void null_result_becomes_system_error() {
        BusinessException e = assertThrows(BusinessException.class, () -> ResultChecks.check(null));
        assertEquals(ResultCode.SYSTEM_ERROR, e.getResultCode());
    }

    @Test
    void non_success_codes_are_not_swallowed() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> ResultChecks.check(Result.error(ResultCode.BUSINESS_ERROR, "boom")));
        assertEquals(ResultCode.BUSINESS_ERROR, e.getResultCode());
    }

    @Test
    void maps_400_401_403_404_by_status_code() {
        assertEquals(ResultCode.BAD_REQUEST,
                assertThrows(BusinessException.class,
                        () -> ResultChecks.check(Result.error(ResultCode.BAD_REQUEST, "x"))).getResultCode());
        assertEquals(ResultCode.UNAUTHORIZED,
                assertThrows(BusinessException.class,
                        () -> ResultChecks.check(Result.error(ResultCode.UNAUTHORIZED, "x"))).getResultCode());
        assertEquals(ResultCode.FORBIDDEN,
                assertThrows(BusinessException.class,
                        () -> ResultChecks.check(Result.error(ResultCode.FORBIDDEN, "x"))).getResultCode());
        assertEquals(ResultCode.NOT_FOUND,
                assertThrows(BusinessException.class,
                        () -> ResultChecks.check(Result.error(ResultCode.NOT_FOUND, "x"))).getResultCode());
    }
}
