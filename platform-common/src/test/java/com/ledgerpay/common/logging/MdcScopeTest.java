package com.ledgerpay.common.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class MdcScopeTest {

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void with_setsValueInsideAndRemovesItAfterwards() {
        try (MdcScope ignored = MdcScope.with(MdcKeys.CORRELATION_ID, "abc")) {
            assertThat(MDC.get(MdcKeys.CORRELATION_ID)).isEqualTo("abc");
        }

        assertThat(MDC.get(MdcKeys.CORRELATION_ID)).isNull();
    }

    @Test
    void and_setsSeveralValues() {
        try (MdcScope ignored = MdcScope.with(MdcKeys.CORRELATION_ID, "abc").and(MdcKeys.EVENT_ID, "evt-1")) {
            assertThat(MDC.get(MdcKeys.CORRELATION_ID)).isEqualTo("abc");
            assertThat(MDC.get(MdcKeys.EVENT_ID)).isEqualTo("evt-1");
        }

        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @Test
    void close_restoresTheValueThatWasThereBefore() {
        MDC.put(MdcKeys.USER_ID, "outer");

        try (MdcScope ignored = MdcScope.with(MdcKeys.USER_ID, "inner")) {
            assertThat(MDC.get(MdcKeys.USER_ID)).isEqualTo("inner");
        }

        assertThat(MDC.get(MdcKeys.USER_ID)).isEqualTo("outer");
    }

    @Test
    void close_sameKeySetTwice_restoresTheOriginalValue() {
        MDC.put(MdcKeys.USER_ID, "outer");

        try (MdcScope ignored = MdcScope.with(MdcKeys.USER_ID, "first").and(MdcKeys.USER_ID, "second")) {
            assertThat(MDC.get(MdcKeys.USER_ID)).isEqualTo("second");
        }

        assertThat(MDC.get(MdcKeys.USER_ID)).isEqualTo("outer");
    }

    @Test
    void with_nullValue_isIgnored() {
        try (MdcScope ignored = MdcScope.with(MdcKeys.USER_ID, null)) {
            assertThat(MDC.get(MdcKeys.USER_ID)).isNull();
        }
    }

    @Test
    void close_runsEvenWhenTheBlockThrows() {
        assertThatThrownBy(() -> {
            try (MdcScope ignored = MdcScope.with(MdcKeys.CORRELATION_ID, "abc")) {
                throw new IllegalStateException("boom");
            }
        }).isInstanceOf(IllegalStateException.class);

        assertThat(MDC.get(MdcKeys.CORRELATION_ID)).isNull();
    }
}
