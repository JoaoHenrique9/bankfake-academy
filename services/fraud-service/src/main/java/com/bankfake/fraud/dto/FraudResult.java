package com.bankfake.fraud.dto;

import com.bankfake.fraud.model.Decision;

public record FraudResult(int score, Decision decision) {
}
