package com.ticketcloud.payment.controller;

import com.ticketcloud.common.context.UserContext;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.payment.dto.PayRequest;
import com.ticketcloud.payment.service.PaymentService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payment")
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping
    public Result<Void> pay(@Valid @RequestBody PayRequest req, HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        paymentService.pay(userId, req.getOrderNo(), req.getChannel());
        return Result.success();
    }
}
