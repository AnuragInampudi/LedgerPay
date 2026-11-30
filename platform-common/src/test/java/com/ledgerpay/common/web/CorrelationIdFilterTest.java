package com.ledgerpay.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.ledgerpay.common.logging.MdcKeys;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;

class CorrelationIdFilterTest {

    private final CorrelationIdFilter filter = new CorrelationIdFilter();
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    /** Remembers what the MDC contained while the "controller" was running. */
    private final AtomicReference<String> seenInsideChain = new AtomicReference<>();
    private final FilterChain capturingChain =
            (req, res) -> seenInsideChain.set(MDC.get(MdcKeys.CORRELATION_ID));

    @Test
    void headerPresent_isUsedInMdcAndEchoedInResponse() throws Exception {
        request.addHeader(CorrelationIdFilter.HEADER_NAME, "abc-123");

        filter.doFilter(request, response, capturingChain);

        assertThat(seenInsideChain.get()).isEqualTo("abc-123");
        assertThat(response.getHeader(CorrelationIdFilter.HEADER_NAME)).isEqualTo("abc-123");
    }

    @Test
    void headerMissing_generatesAUuid() throws Exception {
        filter.doFilter(request, response, capturingChain);

        String generated = response.getHeader(CorrelationIdFilter.HEADER_NAME);
        assertThat(UUID.fromString(generated)).isNotNull();
        assertThat(seenInsideChain.get()).isEqualTo(generated);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "has space",
        "line\nbreak",
        "<script>",
        // 65 characters: one more than allowed
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    })
    @DisplayName("an unsafe header value is replaced, never written to the log")
    void headerUnsafe_isReplacedByAGeneratedId(String unsafe) throws Exception {
        request.addHeader(CorrelationIdFilter.HEADER_NAME, unsafe);

        filter.doFilter(request, response, capturingChain);

        assertThat(seenInsideChain.get()).isNotEqualTo(unsafe);
        assertThat(UUID.fromString(seenInsideChain.get())).isNotNull();
    }

    @Test
    void afterTheRequest_mdcIsClean() throws Exception {
        filter.doFilter(request, response, capturingChain);

        assertThat(MDC.get(MdcKeys.CORRELATION_ID)).isNull();
    }

    @Test
    void whenTheChainThrows_mdcIsStillCleaned() {
        FilterChain failingChain = (req, res) -> {
            throw new ServletException("boom");
        };

        assertThatThrownBy(() -> filter.doFilter(request, response, failingChain))
                .isInstanceOf(ServletException.class);

        assertThat(MDC.get(MdcKeys.CORRELATION_ID)).isNull();
    }
}
