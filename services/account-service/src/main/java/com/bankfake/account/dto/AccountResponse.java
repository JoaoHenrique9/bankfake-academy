package com.bankfake.account.dto;

import com.bankfake.account.model.Account;
import java.io.Serializable;
import java.math.BigDecimal;
import java.util.UUID;

/** Serializable porque é armazenado no cache Redis (serialização JDK padrão). */
public record AccountResponse(UUID id, String ownerUserId, BigDecimal balance) implements Serializable {

    public static AccountResponse from(Account a) {
        return new AccountResponse(a.getId(), a.getOwnerUserId(), a.getBalance());
    }
}
