package com.bankfake.fraud.service;

import com.bankfake.fraud.dto.FraudResult;
import com.bankfake.fraud.model.FraudCheck;
import com.bankfake.fraud.repository.FraudCheckRepository;
import java.math.BigDecimal;
import org.springframework.stereotype.Service;

@Service
public class FraudService {

    private final FraudRules rules;
    private final FraudCheckRepository repository;

    public FraudService(FraudRules rules, FraudCheckRepository repository) {
        this.rules = rules;
        this.repository = repository;
    }

    /** Avalia as regras e registra a verificação. */
    public FraudResult check(String accountId, BigDecimal amount) {
        FraudResult result = rules.evaluate(accountId, amount);
        repository.save(new FraudCheck(accountId, amount, result.score(), result.decision()));
        return result;
    }
}
