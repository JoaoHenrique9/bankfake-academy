package com.bankfake.account.service;

import com.bankfake.account.dto.AccountResponse;
import com.bankfake.account.model.Account;
import com.bankfake.account.repository.AccountRepository;
import com.bankfake.common.BusinessRuleException;
import com.bankfake.common.NotFoundException;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {

    public static final String CACHE = "accounts";

    private final AccountRepository repository;

    public AccountService(AccountRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public AccountResponse create(String ownerUserId, BigDecimal initial) {
        Account account = new Account(UUID.randomUUID(), ownerUserId, initial.setScale(2));
        return AccountResponse.from(repository.save(account));
    }

    @Cacheable(cacheNames = CACHE, key = "#id")
    @Transactional(readOnly = true)
    public AccountResponse find(UUID id) {
        return repository.findById(id)
                .map(AccountResponse::from)
                .orElseThrow(() -> notFound(id));
    }

    @CacheEvict(cacheNames = CACHE, key = "#id")
    @Transactional
    public AccountResponse debit(UUID id, BigDecimal amount) {
        Account account = repository.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
        if (account.getBalance().compareTo(amount) < 0) {
            throw new BusinessRuleException("Saldo insuficiente na conta " + id);
        }
        account.setBalance(account.getBalance().subtract(amount));
        return AccountResponse.from(account);
    }

    @CacheEvict(cacheNames = CACHE, key = "#id")
    @Transactional
    public AccountResponse credit(UUID id, BigDecimal amount) {
        Account account = repository.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
        account.setBalance(account.getBalance().add(amount));
        return AccountResponse.from(account);
    }

    private static NotFoundException notFound(UUID id) {
        return new NotFoundException("Conta não encontrada: " + id);
    }
}
