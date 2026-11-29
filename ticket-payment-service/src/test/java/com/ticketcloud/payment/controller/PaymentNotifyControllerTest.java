package com.ticketcloud.payment.controller;

import com.ticketcloud.payment.service.PaymentSettlementService;
import com.ticketcloud.payment.wechat.WechatPayCallbackVerifier;
import com.ticketcloud.payment.wechat.WechatPayException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentNotifyControllerTest {

    private final WechatPayCallbackVerifier verifier = mock(WechatPayCallbackVerifier.class);
    private final PaymentSettlementService settlement = mock(PaymentSettlementService.class);
    private final PaymentNotifyController controller =
            new PaymentNotifyController(verifier, settlement, new SimpleMeterRegistry());

    @Test
    void missing_signature_headers_returns_401() {
        ResponseEntity<Map<String, String>> response =
                controller.notify("{}", null, null, null, null);

        assertEquals(401, response.getStatusCode().value());
        verifyNoInteractions(verifier);
    }

    @Test
    void verifier_failure_returns_its_status() {
        when(verifier.verify(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new WechatPayException(400, "PARAM_ERROR", "金额不一致"));

        ResponseEntity<Map<String, String>> response =
                controller.notify("{}", "sig", "123", "nonce", "serial");

        assertEquals(400, response.getStatusCode().value());
    }

    @Test
    void successful_notify_returns_success_body() {
        when(verifier.verify(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(null);

        ResponseEntity<Map<String, String>> response =
                controller.notify("{}", "sig", "123", "nonce", "serial");

        assertEquals(200, response.getStatusCode().value());
        assertEquals("SUCCESS", response.getBody().get("code"));
    }
}
