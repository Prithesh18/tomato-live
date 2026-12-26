package com.tomato.live.payment;

import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PaymentController {
    private final PaymentService payments;

    public PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    /** The raw bytes are signed, so the body must not be parsed before the check. */
    @PostMapping("/api/payments/webhook")
    public Map<String, Object> webhook(@RequestBody byte[] body,
                                       @RequestHeader(value = "X-Signature", required = false) String signature) {
        payments.verify(body, signature);
        return payments.handle(body);
    }
}
