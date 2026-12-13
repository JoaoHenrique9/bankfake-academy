package com.bankfake.ops.fault;

import java.util.Map;
import java.util.Set;

/** Um mecanismo de falha do catálogo. {@link #revert} deve ser idempotente. */
public interface FaultHandler {

    FaultDescriptor descriptor();

    void inject(Map<String, String> params);

    void revert(Map<String, String> params);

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
