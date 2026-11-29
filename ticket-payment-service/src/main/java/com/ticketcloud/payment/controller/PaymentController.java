package com.ticketcloud.payment.controller;

import com.ticketcloud.common.context.UserContext;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.payment.dto.PayRequest;
import com.ticketcloud.payment.dto.PaymentStatusResponse;
import com.ticketcloud.payment.dto.PrepayResponse;
import com.ticketcloud.payment.service.PaymentService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payment")
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping("/prepay")
    public Result<PrepayResponse> prepay(@Valid @RequestBody PayRequest req,
                                         HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(paymentService.prepay(userId, req.getOrderNo()));
    }

    @GetMapping("/{paymentNo}")
    public Result<PaymentStatusResponse> status(@PathVariable String paymentNo,
                                                HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(paymentService.getPayment(userId, paymentNo));
    }
}
