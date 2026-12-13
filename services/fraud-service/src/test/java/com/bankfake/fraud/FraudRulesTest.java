package com.bankfake.fraud;

import static org.assertj.core.api.Assertions.assertThat;

import com.bankfake.fraud.dto.FraudResult;
import com.bankfake.fraud.model.Decision;
import com.bankfake.fraud.repository.VelocityCounter;
import com.bankfake.fraud.service.FraudRules;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FraudRulesTest {

    static class InMemoryCounter implements VelocityCounter {
        private final Map<String, Long> counts = new HashMap<>();

        @Override
        public long increment(String accountId) {
            return counts.merge(accountId, 1L, Long::sum);
        }
    }

    private final FraudRules rules = new FraudRules(new InMemoryCounter());

    @Test
    void largeAmountDenied() {
        FraudResult result = rules.evaluate("acc-1", new BigDecimal("10000.01"));
        assertThat(result.decision()).isEqualTo(Decision.DENY);
        assertThat(result.score()).isEqualTo(90);
    }

    @Test
    void sixthCheckInAMinuteIsReview() {
        for (int i = 1; i <= 5; i++) {
            assertThat(rules.evaluate("acc-2", new BigDecimal("10.00")).decision()).isEqualTo(Decision.APPROVE);
        }
        FraudResult sixth = rules.evaluate("acc-2", new BigDecimal("10.00"));
        assertThat(sixth.decision()).isEqualTo(Decision.REVIEW);
        assertThat(sixth.score()).isEqualTo(60);
    }

    @Test
    void normalIsApproved() {
        FraudResult result = rules.evaluate("acc-3", new BigDecimal("10000.00"));
        assertThat(result.decision()).isEqualTo(Decision.APPROVE);
        assertThat(result.score()).isEqualTo(10);
    }
}
