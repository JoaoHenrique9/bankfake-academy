package com.bankfake.ops.adapter;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Propriedades {@code ops.*} usadas pelos adaptadores.
 *
 * @param services nome do serviço Compose para a URL base ({@code ops.services.<nome>.url})
 */
@ConfigurationProperties("ops")
public record AdapterProperties(String chaosToken, Map<String, Service> services) {

    public record Service(String url) { }

    public AdapterProperties {
        services = services == null ? Map.of() : services;
        chaosToken = chaosToken == null ? "" : chaosToken;
    }
}
