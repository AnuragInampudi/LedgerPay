package com.ledgerpay.payment.client;

import org.slf4j.MDC;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.PostMapping;

import com.ledgerpay.common.logging.MdcKeys;
import com.ledgerpay.common.web.CorrelationIdFilter;
import com.ledgerpay.payment.config.PaymentProperties.ServiceClientProperties;

import feign.RequestInterceptor;
import feign.auth.BasicAuthRequestInterceptor;

/** The one call payment-service makes to auth-service: "give me a service token". */
@FeignClient(name = "auth-service", url = "${ledgerpay.clients.auth-service.url:}",
        configuration = AuthClient.Config.class)
public interface AuthClient {

    record ServiceTokenResponse(String accessToken, long expiresIn) {

        /** A token is a credential: never let it reach a log through toString(). */
        @Override
        public String toString() {
            return "ServiceTokenResponse[accessToken=***, expiresIn=" + expiresIn + "]";
        }
    }

    @PostMapping("/api/v1/auth/service-token")
    ServiceTokenResponse serviceToken();

    /** Per-client settings (not a {@code @Configuration}; see AccountClientConfig for why). */
    class Config {

        /** Sends the client ID and secret as HTTP Basic credentials. The secret comes from the environment. */
        @Bean
        RequestInterceptor serviceClientCredentials(ServiceClientProperties client) {
            return new BasicAuthRequestInterceptor(client.clientId(), client.clientSecret());
        }

        @Bean
        RequestInterceptor authCorrelationId() {
            return template -> {
                String correlationId = MDC.get(MdcKeys.CORRELATION_ID);
                if (correlationId != null) {
                    template.header(CorrelationIdFilter.HEADER_NAME, correlationId);
                }
            };
        }
    }
}
