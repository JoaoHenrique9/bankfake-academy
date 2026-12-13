package com.bankfake.ops.fault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bankfake.ops.fault.FaultDescriptor.Layer;
import com.bankfake.ops.fault.FaultDescriptor.Profile;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ProfileGuardTest {

    static final List<String> LITE = List.of("postgres", "redis", "toxiproxy", "account-service",
            "transfer-service", "api-gateway");
    static final List<String> FULL = List.of("postgres", "redis", "toxiproxy", "account-service",
            "transfer-service", "api-gateway", "kafka", "fraud-service", "statement-service",
            "notification-service", "external-bank-mock");

    static ProfileGuard lite() {
        return new ProfileGuard("lite", LITE, FULL);
    }

    static ProfileGuard full() {
        return new ProfileGuard("full", LITE, FULL);
    }

    private static FaultDescriptor descriptor(Profile min) {
        return new FaultDescriptor("x", "x", "x", Layer.CONTAINER, min, true, null, List.of());
    }

    @Test
    void fullOnlyFaultIsBlockedInLiteOnly() {
        assertThat(lite().blockedReason(descriptor(Profile.full))).contains("requer perfil completo");
        assertThat(lite().blockedReason(descriptor(Profile.lite))).isEmpty();
        assertThat(full().blockedReason(descriptor(Profile.full))).isEmpty();
    }

    @Test
    void serviceOutsideTheLiteProfileIs409WithClearMessage() {
        assertThatThrownBy(() -> lite().checkServices(Set.of("fraud-service")))
                .isInstanceOf(FaultConflictException.class)
                .hasMessage("o serviço fraud-service não roda no perfil lite (requer perfil completo)");
        assertThatCode(() -> lite().checkServices(Set.of("transfer-service"))).doesNotThrowAnyException();
        assertThatCode(() -> full().checkServices(Set.of("fraud-service"))).doesNotThrowAnyException();
    }

    @Test
    void unknownServiceIs400() {
        assertThatThrownBy(() -> full().checkServices(Set.of("nao-existe")))
                .isInstanceOf(FaultInvalidParamException.class).hasMessageContaining("nao-existe");
    }
}
