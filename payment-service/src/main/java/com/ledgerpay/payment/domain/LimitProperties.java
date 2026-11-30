package com.ledgerpay.payment.domain;

import java.math.BigDecimal;

/**
 * The outgoing limits, per customer and currency. Bound from {@code ledgerpay.limits.*}, which
 * comes from the Config Server and can be changed while the service runs (see LimitSettings).
 *
 * @param dailyAmount       most a customer may send in one UTC day
 * @param singleTransferMax most a single payment may be
 */
public record LimitProperties(BigDecimal dailyAmount, BigDecimal singleTransferMax) {
}
