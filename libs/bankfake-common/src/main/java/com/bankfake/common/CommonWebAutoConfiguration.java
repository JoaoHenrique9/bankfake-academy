package com.bankfake.common;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.context.annotation.Bean;

/** Beans web comuns; só em aplicações servlet (o gateway reativo ignora). */
@AutoConfiguration
@ConditionalOnWebApplication(type = Type.SERVLET)
public class CommonWebAutoConfiguration {

    @Bean
    BaggageMdcFilter baggageMdcFilter() {
        return new BaggageMdcFilter();
    }

    @Bean
    ProblemHandler problemHandler() {
        return new ProblemHandler();
    }
}
