package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultHandler;
import com.bankfake.ops.fault.FaultService;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@code tc netem} via container Pumba de vida curta no transfer-service.
 *
 * <p>O id do container Pumba fica em memória (a API de {@link FaultHandler} não devolve estado). Se o
 * ops-control reiniciar, a reversão cai no plano B: remove todo container {@code bankfake.pumba=true}
 * rotulado com {@code bankfake.pumba.target=transfer-service}.
 *
 * <p>Toda injeção tem prazo ({@link #LIFETIME} se nenhum foi pedido), com duas redes de segurança independentes: o
 * Pumba desfaz a regra sozinho no fim do prazo, mesmo com o ops-control fora do ar, e o ops-control corrige a falha
 * expirada, mesmo que o Pumba tenha morrido.
 */
public class PumbaFault implements FaultHandler {

    static final String SERVICE = "transfer-service";
    static final Duration LIFETIME = Duration.ofMinutes(10);

    private final FaultMeta meta;
    private final DockerGateway docker;
    private final ArgsBuilder args;
    private final AtomicReference<String> containerId = new AtomicReference<>();

    PumbaFault(FaultMeta meta, DockerGateway docker, ArgsBuilder args) {
        this.meta = meta;
        this.docker = docker;
        this.args = args;
    }

    /** Avaliado a cada chamada: a disponibilidade do Pumba pode mudar depois do boot. */
    @Override
    public FaultDescriptor descriptor() {
        return meta.descriptor(docker.pumbaAvailable(), docker.pumbaUnavailableReason());
    }

    @Override
    public void inject(Map<String, String> params) {
        String target = docker.containerName(SERVICE);
        Duration lifetime = lifetime(params);
        containerId.set(docker.runPumba(args.build(params, target, lifetime), lifetime, SERVICE));
    }

    @Override
    public Optional<Duration> defaultDuration() {
        return Optional.of(LIFETIME);
    }

    /** Duração da falha ({@code _durationSeconds}), senão {@link #LIFETIME}. */
    static Duration lifetime(Map<String, String> params) {
        String raw = params.get(FaultService.DURATION_PARAM);
        if (raw != null) {
            try {
                long s = Long.parseLong(raw.trim());
                if (s > 0) {
                    return Duration.ofSeconds(s);
                }
            } catch (NumberFormatException e) {
                // usa o padrão
            }
        }
        return LIFETIME;
    }

    @FunctionalInterface
    interface ArgsBuilder {
        List<String> build(Map<String, String> params, String target, Duration duration);
    }

    @Override
    public void revert(Map<String, String> params) {
        String id = containerId.getAndSet(null);
        if (id != null) {
            docker.removePumba(id);
        }
        docker.removePumbaTargeting(SERVICE);
        docker.clearNetem(SERVICE);
    }

    /** packet-loss e network-delay disputam o mesmo qdisc, então conflitam entre si. */
    @Override
    public Set<String> conflictKeys(Map<String, String> params) {
        return Set.of("netem:" + SERVICE);
    }
}
