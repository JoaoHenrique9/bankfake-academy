package com.bankfake.ops.fault;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Um mecanismo de falha do catálogo. {@link #revert} deve ser idempotente. */
public interface FaultHandler {

    FaultDescriptor descriptor();

    void inject(Map<String, String> params);

    void revert(Map<String, String> params);

    /**
     * Desfaz uma injeção que acabou de falhar (nada garante que algo foi aplicado). Diferente de {@link #revert},
     * não deve esperar o serviço voltar: roda na thread da requisição HTTP. Por padrão, é o próprio {@code revert}.
     */
    default void rollbackInject(Map<String, String> params) {
        revert(params);
    }

    /** Prazo aplicado quando quem injeta não pede um; vazio = a falha fica ativa até ser desligada. */
    default Optional<Duration> defaultDuration() {
        return Optional.empty();
    }

    /** Serviços do Compose que a falha precisa que estejam rodando; o perfil recusa cedo se algum não roda. */
    default Set<String> requiredServices(Map<String, String> params) {
        return Set.of();
    }

    /** Duas falhas ativas com chaves em comum conflitam (mesmo alvo e mesmo mecanismo). */
    default Set<String> conflictKeys(Map<String, String> params) {
        return Set.of(descriptor().id());
    }

    /** Valida os parâmetros antes de qualquer registro; lança {@link FaultInvalidParamException} (HTTP 400). */
    default void validate(Map<String, String> params) {
    }

    /** Falhas auxiliares (ex.: regra de endpoint personalizada) não aparecem no catálogo. */
    default boolean listedInCatalog() {
        return true;
    }
}
