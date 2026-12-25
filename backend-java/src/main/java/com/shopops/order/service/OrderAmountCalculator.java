package com.shopops.order.service;

import org.springframework.stereotype.Component;

import java.util.List;

/** Pure backend amount calculation (T08: no coupons; freight from ORDER store config). */
@Component
public class OrderAmountCalculator {
    public Amounts calculate(List<Line> lines, OrderConfigService.OrderConfig config) {
        long total = 0L;
        for (Line line : lines) {
            if (line.unitPriceCents() < 0 || line.quantity() < 1) {
                throw new IllegalStateException("Invalid order line");
            }
            total = Math.addExact(total, Math.multiplyExact(line.unitPriceCents(), line.quantity()));
        }
        long freight = total >= config.freeShippingThresholdCents() ? 0L : config.freightFlatCents();
        long discount = 0L;
        long payable = total - discount + freight;
        if (payable < 0) {
            throw new IllegalStateException("Payable amount must be non-negative");
        }
        return new Amounts(total, discount, freight, payable);
    }

    public record Line(long unitPriceCents, int quantity) {
    }

    public record Amounts(long totalItemCents, long discountCents, long freightCents,
                          long payableCents) {
    }
}
