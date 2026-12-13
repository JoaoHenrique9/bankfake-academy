package com.bankfake.fraud.service;

import com.bankfake.fraud.dto.FraudResult;
import com.bankfake.fraud.model.Decision;
import com.bankfake.fraud.repository.VelocityCounter;
import java.math.BigDecimal;
import org.springframework.stereotype.Component;

@Component
public class FraudRules {

    public static final BigDecimal DENY_THRESHOLD = new BigDecimal("10000.00");
    public static final int MAX_CHECKS_PER_WINDOW = 5;

    private final VelocityCounter counter;

    public FraudRules(VelocityCounter counter) {
        this.counter = counter;
    }

    public FraudResult evaluate(String accountId, BigDecimal amount) {
        // Toda verificação conta para a janela de velocidade, inclusive as negadas.
        long checks = counter.increment(accountId);
        if (amount.compareTo(DENY_THRESHOLD) > 0) {
            return new FraudResult(90, Decision.DENY);
        }
        if (checks > MAX_CHECKS_PER_WINDOW) {
            return new FraudResult(60, Decision.REVIEW);
        }
        return new FraudResult(10, Decision.APPROVE);
    }
}
