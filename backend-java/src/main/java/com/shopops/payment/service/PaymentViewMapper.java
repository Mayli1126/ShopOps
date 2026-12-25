package com.shopops.payment.service;

import com.shopops.payment.dto.MockPaymentInfo;
import com.shopops.payment.dto.PaymentResponse;
import com.shopops.payment.dto.PaymentSummaryResponse;
import com.shopops.payment.repository.PaymentRows.PaymentRow;
import org.springframework.stereotype.Component;

/** Maps payments rows to D22 Payment/PaymentSummary responses with mock_payment gate. */
@Component
public class PaymentViewMapper {
    private final PaymentFeatureGuard featureGuard;

    public PaymentViewMapper(PaymentFeatureGuard featureGuard) {
        this.featureGuard = featureGuard;
    }

    public PaymentResponse toResponse(PaymentRow row) {
        MockPaymentInfo mockInfo = featureGuard.mockInfoForChannel(row.channel());
        return new PaymentResponse(
                row.id(), row.orderId(), row.storeId(), row.userId(), row.amountCents(),
                row.attemptNo(), row.status(), row.channel(), row.externalPaymentNo(),
                row.callbackId(), row.paidAt(), row.createdAt(), row.updatedAt(), mockInfo);
    }

    public PaymentSummaryResponse toSummary(PaymentRow row) {
        MockPaymentInfo mockInfo = featureGuard.mockInfoForChannel(row.channel());
        return new PaymentSummaryResponse(
                row.id(), row.orderId(), row.amountCents(), row.attemptNo(), row.status(),
                row.channel(), row.paidAt(), mockInfo);
    }
}
