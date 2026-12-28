package com.bankfake.ops.portal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bankfake.ops.fault.ProfileGuard;
import com.bankfake.ops.portal.PortalController.ServiceLink;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/** Usa o application.yml de verdade: são os links que o aluno abre. */
class PortalControllerTest {

    static final List<String> LITE = List.of("account-service", "transfer-service", "api-gateway");
    static final List<String> FULL = List.of("account-service", "transfer-service", "api-gateway",
            "fraud-service", "statement-service", "notification-service");

    private PortalController.Portal portal(String profile) throws Exception {
        var env = new StandardEnvironment();
        new YamlPropertySourceLoader().load("app", new ClassPathResource("application.yml"))
                .forEach(env.getPropertySources()::addLast);
        var properties = Binder.get(env).bind("ops.portal", PortalProperties.class).get();
        return new PortalController(properties, new ProfileGuard(profile, LITE, FULL)).portal();
    }

    @Test
    void fullListsSixAvailableSwaggers() throws Exception {
        var portal = portal("full");

        assertThat(portal.grafanaUrl()).isEqualTo("http://localhost:3000");
        assertThat(portal.services()).hasSize(6).allMatch(ServiceLink::available);
        assertThat(portal.services()).extracting(ServiceLink::swaggerUrl)
                .contains("http://localhost:8080/swagger-ui.html", "http://localhost:8085/swagger-ui.html");
        assertThat(portal.services().get(1).openApiUrl()).isEqualTo("http://localhost:8081/v3/api-docs");
    }

    @Test
    void liteBlocksServicesThatDoNotRun() throws Exception {
        assertThat(portal("lite").services()).filteredOn(s -> !s.available())
                .extracting(ServiceLink::id, ServiceLink::unavailableReason).containsExactly(
                        org.assertj.core.groups.Tuple.tuple("fraud-service", "requer perfil completo"),
                        org.assertj.core.groups.Tuple.tuple("statement-service", "requer perfil completo"),
                        org.assertj.core.groups.Tuple.tuple("notification-service", "requer perfil completo"));
    }
}
