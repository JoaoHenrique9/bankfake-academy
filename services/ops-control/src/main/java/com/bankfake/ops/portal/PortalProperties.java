package com.bankfake.ops.portal;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Endereços públicos ({@code ops.portal.*}): os que o navegador do aluno abre, não os da rede do Compose. */
@ConfigurationProperties("ops.portal")
public record PortalProperties(String grafanaUrl, List<Service> services) {

    public record Service(String id, String name, String description, String url) { }

    public PortalProperties {
        services = services == null ? List.of() : List.copyOf(services);
    }
}
