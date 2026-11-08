package com.ticketcloud.user.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.user.dto.AccountResponse;
import com.ticketcloud.user.dto.AmountRequest;
import com.ticketcloud.user.dto.DeductRequest;
import com.ticketcloud.user.service.AccountService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/**
 * 内部接口，供 order-service 通过 Feign 调用。
 *
 * 路径统一在 /api/account 下，与面向用户的 /api/user 分开 ——
 * 这样计划 3 配网关时可以只放行 /api/user/**，
 * 把 /api/account/** 留在内网（网关不做 StripPrefix，路径即边界）。
 */
@RestController
@RequestMapping("/api/account")
public class AccountController {

    private final AccountService accountService;

    public AccountController(AccountService accountService) {
        this.accountService = accountService;
    }

    @PostMapping("/freeze")
    public Result<Void> freeze(@Valid @RequestBody AmountRequest req) {
        accountService.freeze(req.getUserId(), req.getAmount(), req.getOrderNo());
        return Result.success();
    }

    @PostMapping("/deduct")
    public Result<Void> deductFrozen(@Valid @RequestBody DeductRequest req) {
        accountService.deductFrozen(req.getUserId(), req.getAmount(), req.getOrderNo());
        return Result.success();
    }

    @PostMapping("/unfreeze")
    public Result<Void> unfreeze(@Valid @RequestBody AmountRequest req) {
        accountService.unfreeze(req.getUserId(), req.getAmount(), req.getOrderNo());
        return Result.success();
    }

    @GetMapping("/{userId}")
    public Result<AccountResponse> get(@PathVariable Long userId) {
        return Result.success(accountService.getAccount(userId));
    }
}
