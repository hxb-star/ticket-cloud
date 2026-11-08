package com.ticketcloud.order.client;

import com.ticketcloud.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

@FeignClient(name = "ticket-user-service", fallbackFactory = AccountClientFallbackFactory.class)
public interface AccountClient {

    @PostMapping("/api/account/freeze")
    Result<Void> freeze(@RequestBody Map<String, Object> body);

    @PostMapping("/api/account/deduct")
    Result<Void> deduct(@RequestBody Map<String, Object> body);

    @PostMapping("/api/account/unfreeze")
    Result<Void> unfreeze(@RequestBody Map<String, Object> body);
}
