package com.bankfake.ops.fault;

import com.bankfake.ops.recovery.RecoveryCheck;
import com.bankfake.ops.recovery.RecoveryResult;
import com.bankfake.ops.recovery.RecoveryVerifier;
import java.util.List;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Verificador que confirma a recuperação na hora, para testes que não tratam de recuperação. */
@TestConfiguration
public class StubRecoveryConfig {

    public static final Answer<Object> RECOVERED = inv -> new RecoveryResult(true, List.of(
            new RecoveryCheck("containers", true, "ok"),
            new RecoveryCheck("error_rate", true, "sem tráfego"),
            new RecoveryCheck("cause_alerts", true, "nenhum")));

    @Bean
    @Primary
    RecoveryVerifier alwaysRecoveredVerifier() {
        return Mockito.mock(RecoveryVerifier.class, RECOVERED);
    }
}
