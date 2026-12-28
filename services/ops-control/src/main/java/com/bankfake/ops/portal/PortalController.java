package com.bankfake.ops.portal;

import com.bankfake.ops.fault.ProfileGuard;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Links do Developer Portal e endereço do Grafana para o Trace Explorer. */
@RestController
@EnableConfigurationProperties(PortalProperties.class)
public class PortalController {

    public record Portal(String profile, String grafanaUrl, List<ServiceLink> services) { }

    public record ServiceLink(String id, String name, String description, String swaggerUrl, String openApiUrl,
                              boolean available, String unavailableReason) { }

    private final PortalProperties properties;
    private final ProfileGuard profile;

    public PortalController(PortalProperties properties, ProfileGuard profile) {
        this.properties = properties;
        this.profile = profile;
    }

    @GetMapping("/api/portal")
    public Portal portal() {
        List<ServiceLink> links = properties.services().stream().map(s -> {
            boolean available = profile.runs(s.id());
            return new ServiceLink(s.id(), s.name(), s.description(), s.url() + "/swagger-ui.html",
                    s.url() + "/v3/api-docs", available, available ? null : ProfileGuard.REQUIRES_FULL);
        }).toList();
        return new Portal(profile.profile().name(), properties.grafanaUrl(), links);
    }
}
