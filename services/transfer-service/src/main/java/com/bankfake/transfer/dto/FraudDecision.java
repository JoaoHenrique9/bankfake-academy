package com.bankfake.transfer.dto;

public record FraudDecision(int score, String decision) {

    public boolean denied() {
        return "DENY".equals(decision);
    }
}
