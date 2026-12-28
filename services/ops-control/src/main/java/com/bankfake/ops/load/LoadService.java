package com.bankfake.ops.load;

import com.bankfake.ops.adapter.AdapterException;
import com.bankfake.ops.events.OpsEvents;
import com.bankfake.ops.fault.FaultConflictException;
import com.bankfake.ops.fault.ProfileGuard;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Uma carga por vez, contra o api-gateway. Guarda a última para a tela mostrar o resultado. */
@Service
public class LoadService {

    static final String EVENT = "load.progress";
    private static final Logger log = LoggerFactory.getLogger(LoadService.class);
    private static final int MAX_ACCOUNTS = 20;
    private static final BigDecimal BALANCE = new BigDecimal("1000000.00");

    private final GatewayClient gateway;
    private final BaseRules baseRules;
    private final OpsEvents events;
    private final ProfileGuard profile;
    private LoadRun current; // protegido por "this"

    public LoadService(GatewayClient gateway, BaseRules baseRules, OpsEvents events, ProfileGuard profile) {
        this.gateway = gateway;
        this.baseRules = baseRules;
        this.events = events;
        this.profile = profile;
    }

    public LoadStatus start(LoadConfig config) {
        config.validate(profile.profile());
        LoadRun run = new LoadRun(config, gateway);
        LoadRun previous;
        synchronized (this) {
            if (current != null && current.state().live()) {
                throw new FaultConflictException("já existe uma carga em execução");
            }
            previous = current;
            current = run; // reserva a vaga: a preparação fala com o gateway, fora do lock
        }
        boolean launched = false;
        try {
            launched = prepareAndLaunch(run, config);
        } catch (AdapterException e) {
            throw new LoadStartException("a carga não começou: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LoadStartException("a carga não começou: preparação interrompida", e);
        } finally {
            if (!launched) {
                run.abandon();
                baseRules.remove(config);
                synchronized (this) {
                    if (!run.stopRequested()) {
                        current = previous;
                    }
                }
            }
        }
        return run.status();
    }

    /** @return false se pediram para parar durante a preparação */
    private boolean prepareAndLaunch(LoadRun run, LoadConfig config) throws InterruptedException {
        List<String> accounts = new ArrayList<>();
        int count = Math.clamp(config.users(), 2, MAX_ACCOUNTS);
        for (int i = 1; i <= count; i++) {
            if (run.stopRequested()) {
                return false;
            }
            accounts.add(gateway.createAccount("load-user-" + i, BALANCE));
        }
        String empty = gateway.createAccount("load-user-sem-saldo", new BigDecimal("0.00"));
        run.markStarted();
        baseRules.install(config, run.endsAt());
        if (run.stopRequested()) {
            return false;
        }
        run.launch(List.copyOf(accounts), empty, () -> baseRules.remove(config),
                status -> events.broadcast(EVENT, status));
        log.info("Carga iniciada: {}", config);
        return true;
    }

    /** Pede a parada e volta na hora; sem carga em execução, não faz nada. */
    public synchronized void stop() {
        if (current != null && current.state().live()) {
            current.requestStop();
        }
    }

    public Optional<LoadStatus> status() {
        LoadRun run;
        synchronized (this) {
            run = current;
        }
        return Optional.ofNullable(run).map(LoadRun::status);
    }
}
