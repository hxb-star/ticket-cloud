package com.ticketcloud.payment.wechat.mock;

import com.ticketcloud.common.context.UserContext;
import com.ticketcloud.common.result.Result;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payment/mock")
@ConditionalOnProperty(name = "ticket.wechatpay.mode", havingValue = "mock")
public class MockPayController {

    private final MockPayService mockPayService;

    public MockPayController(MockPayService mockPayService) {
        this.mockPayService = mockPayService;
    }

    @PostMapping("/{paymentNo}/pay")
    public Result<Void> pay(@PathVariable String paymentNo, HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        mockPayService.simulate(userId, paymentNo);
        return Result.success();
    }
}
