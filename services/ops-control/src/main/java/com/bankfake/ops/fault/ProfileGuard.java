package com.bankfake.ops.fault;

import com.bankfake.ops.fault.FaultDescriptor.Profile;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ProfileGuard {

    public static final String REQUIRES_FULL = "requer perfil completo";

    private final Profile profile;
    private final Set<String> profileServices;
    private final Set<String> knownServices;

    public ProfileGuard(@Value("${bankfake.profile:full}") String profile,
                        @Value("${ops.profile-services.lite}") List<String> lite,
                        @Value("${ops.profile-services.full}") List<String> full) {
        this.profile = Profile.valueOf(profile.trim().toLowerCase());
        this.profileServices = Set.copyOf(this.profile == Profile.lite ? lite : full);
        this.knownServices = Set.copyOf(full);
    }

    public Profile profile() {
        return profile;
    }

    /** O serviço faz parte do perfil em execução. */
    public boolean runs(String service) {
        return profileServices.contains(service);
    }

    /** Por que o perfil atual bloqueia a falha (hoje: só falhas full-only no lite); vazio se não bloqueia. */
    public Optional<String> blockedReason(FaultDescriptor descriptor) {
        if (descriptor.minProfile() == Profile.full && profile == Profile.lite) {
            return Optional.of(REQUIRES_FULL);
        }
        return Optional.empty();
    }

    /** Recusa (409) falhas que exigem o perfil completo ou que estão indisponíveis. */
    public void check(FaultDescriptor descriptor) {
        Optional<String> blocked = blockedReason(descriptor);
        if (blocked.isPresent()) {
            throw new FaultConflictException(blocked.get());
        }
        if (!descriptor.available()) {
            throw new FaultConflictException(descriptor.unavailableReason() != null
                    ? descriptor.unavailableReason() : "falha indisponível");
        }
    }

    /**
     * Recusa depressa (409) uma falha cujo alvo é um serviço que não roda no perfil atual (ex.: regra no
     * fraud-service em lite); serviço que não existe em perfil nenhum é 400.
     */
    public void checkServices(Set<String> services) {
        for (String service : services) {
            if (!knownServices.contains(service)) {
                throw new FaultInvalidParamException("serviço desconhecido: " + service);
            }
            if (!profileServices.contains(service)) {
                throw new FaultConflictException("o serviço " + service + " não roda no perfil " + profile
                        + " (" + REQUIRES_FULL + ")");
            }
        }
    }
}
