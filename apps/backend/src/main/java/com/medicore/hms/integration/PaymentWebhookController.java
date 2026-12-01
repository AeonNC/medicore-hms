package com.medicore.hms.integration;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

/** Called by the payment gateway, which proves who it is by signing the body. No sign-in. */
@Hidden
@RestController
class PaymentWebhookController {

    record GatewayNotice(UUID intentId, String status) {}

    private final Payments payments;
    private final JsonMapper json;

    PaymentWebhookController(Payments payments, JsonMapper json) {
        this.payments = payments;
        this.json = json;
    }

    @PostMapping("/api/v1/public/payment-webhook")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void notice(@RequestBody String body, @RequestHeader(value = "X-Signature", required = false) String signature) {
        // Checked over the exact bytes received, before anything is read from them.
        if (!payments.signedBy(body, signature)) throw new AccessDeniedException("Bad signature");
        GatewayNotice notice = json.readValue(body, GatewayNotice.class);
        payments.settle(notice.intentId(), "PAID".equals(notice.status()));
    }
}
