package com.bankfake.ops.load;

/** Forma da carga ao longo do tempo. */
public enum LoadPattern {
    /** {@code rps} do início ao fim. */
    CONSTANT,
    /** Sobe em linha reta de {@code rps} a {@code peakRps} ao longo da duração. */
    RAMP,
    /** {@code rps}, com os últimos 10 s de cada 30 s em {@code peakRps}. */
    BURST;

    static final int BURST_PERIOD_SECONDS = 30;
    static final int BURST_PEAK_SECONDS = 10;

    public double targetRps(LoadConfig config, double elapsedSeconds) {
        return switch (this) {
            case CONSTANT -> config.rps();
            case RAMP -> config.rps() + (config.peakRps() - config.rps())
                    * Math.clamp(elapsedSeconds / config.durationSeconds(), 0.0, 1.0);
            case BURST -> elapsedSeconds % BURST_PERIOD_SECONDS >= BURST_PERIOD_SECONDS - BURST_PEAK_SECONDS
                    ? config.peakRps() : config.rps();
        };
    }
}
