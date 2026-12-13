package com.bankfake.ops.fault;

import com.bankfake.ops.fault.FaultDescriptor.Profile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ProfileGuard {

    private final Profile profile;

    public ProfileGuard(@Value("${bankfake.profile:full}") String profile) {
        this.profile = Profile.valueOf(profile.trim().toLowerCase());
    }

    /** Recusa (409) falhas que exigem o perfil completo ou que estão indisponíveis. */
    public void check(FaultDescriptor descriptor) {
        if (descriptor.minProfile() == Profile.full && profile == Profile.lite) {
            throw new FaultConflictException("requer perfil completo");
        }
        if (!descriptor.available()) {
            throw new FaultConflictException(descriptor.unavailableReason() != null
                    ? descriptor.unavailableReason() : "falha indisponível");
        }
    }
}
