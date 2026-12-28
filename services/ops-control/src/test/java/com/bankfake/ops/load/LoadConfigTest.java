package com.bankfake.ops.load;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bankfake.ops.fault.FaultConflictException;
import com.bankfake.ops.fault.FaultDescriptor.Profile;
import com.bankfake.ops.fault.FaultInvalidParamException;
import com.bankfake.ops.load.LoadConfig.Mix;
import org.junit.jupiter.api.Test;

class LoadConfigTest {

    static final Mix LITE_MIX = new Mix(70, 30, 0, 0, 0);

    static LoadConfig config(LoadPattern pattern, int rps, int peak, int users, int duration, Mix mix) {
        return new LoadConfig(pattern, rps, peak, users, duration, mix, 0, 0, 0);
    }

    private static void invalid(LoadConfig config, String field) {
        assertThatThrownBy(() -> config.validate(Profile.full))
                .isInstanceOf(FaultInvalidParamException.class).hasMessageContaining(field);
    }

    @Test
    void acceptsTheLimits() {
        assertThatCode(() -> new LoadConfig(LoadPattern.RAMP, 200, 300, 200, 3600, new Mix(100, 100, 100, 100, 100),
                5000, 50, 50).validate(Profile.full)).doesNotThrowAnyException();
        assertThatCode(() -> config(LoadPattern.CONSTANT, 1, 0, 1, 10, LITE_MIX).validate(Profile.lite))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsValuesOutOfRange() {
        invalid(config(null, 10, 10, 10, 60, LITE_MIX), "pattern");
        invalid(config(LoadPattern.CONSTANT, 0, 0, 10, 60, LITE_MIX), "rps");
        invalid(config(LoadPattern.CONSTANT, 201, 0, 10, 60, LITE_MIX), "rps");
        invalid(config(LoadPattern.RAMP, 20, 19, 10, 60, LITE_MIX), "peakRps");
        invalid(config(LoadPattern.BURST, 20, 301, 10, 60, LITE_MIX), "peakRps");
        invalid(config(LoadPattern.CONSTANT, 10, 0, 0, 60, LITE_MIX), "users");
        invalid(config(LoadPattern.CONSTANT, 10, 0, 10, 9, LITE_MIX), "durationSeconds");
        invalid(config(LoadPattern.CONSTANT, 10, 0, 10, 60, null), "mix");
        invalid(config(LoadPattern.CONSTANT, 10, 0, 10, 60, new Mix(0, 0, 0, 0, 0)), "mix");
        invalid(config(LoadPattern.CONSTANT, 10, 0, 10, 60, new Mix(-1, 5, 0, 0, 0)), "mix.balance");
        invalid(new LoadConfig(LoadPattern.CONSTANT, 10, 0, 10, 60, LITE_MIX, 5001, 0, 0), "baseLatencyMs");
        invalid(new LoadConfig(LoadPattern.CONSTANT, 10, 0, 10, 60, LITE_MIX, 0, 51, 0), "baseErrorPercent");
        invalid(new LoadConfig(LoadPattern.CONSTANT, 10, 0, 10, 60, LITE_MIX, 0, 0, 51), "businessErrorPercent");
    }

    @Test
    void liteRefusesFullOnlyOperations() {
        for (Mix mix : new Mix[] {new Mix(1, 0, 1, 0, 0), new Mix(1, 0, 0, 1, 0), new Mix(1, 0, 0, 0, 1)}) {
            LoadConfig config = config(LoadPattern.CONSTANT, 10, 0, 10, 60, mix);
            assertThatThrownBy(() -> config.validate(Profile.lite))
                    .isInstanceOf(FaultConflictException.class).hasMessageContaining("requer perfil completo");
            assertThatCode(() -> config.validate(Profile.full)).doesNotThrowAnyException();
        }
    }

    @Test
    void patternsFollowTheirShape() {
        LoadConfig constant = config(LoadPattern.CONSTANT, 20, 0, 1, 60, LITE_MIX);
        assertThat(constant.pattern().targetRps(constant, 59)).isEqualTo(20);

        LoadConfig ramp = config(LoadPattern.RAMP, 20, 100, 1, 60, LITE_MIX);
        assertThat(ramp.pattern().targetRps(ramp, 0)).isEqualTo(20);
        assertThat(ramp.pattern().targetRps(ramp, 30)).isEqualTo(60);
        assertThat(ramp.pattern().targetRps(ramp, 60)).isEqualTo(100);

        LoadConfig burst = config(LoadPattern.BURST, 20, 100, 1, 60, LITE_MIX);
        assertThat(burst.pattern().targetRps(burst, 19.9)).isEqualTo(20);
        assertThat(burst.pattern().targetRps(burst, 20)).isEqualTo(100);
        assertThat(burst.pattern().targetRps(burst, 29.9)).isEqualTo(100);
        assertThat(burst.pattern().targetRps(burst, 30)).isEqualTo(20);
    }

    @Test
    void mixPicksByWeight() {
        Mix mix = new Mix(2, 0, 1, 0, 1);

        assertThat(java.util.stream.IntStream.range(0, mix.total()).mapToObj(mix::pick)).containsExactly(
                LoadOperation.BALANCE, LoadOperation.BALANCE, LoadOperation.INTERBANK, LoadOperation.NOTIFICATION);
    }
}
