package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultHandler;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

/**
 * {@code tc netem} via container Pumba de vida curta no transfer-service.
 *
 * <p>O id do container Pumba fica em memória (a API de {@link FaultHandler} não devolve estado). Se o
 * ops-control reiniciar, a reversão cai no plano B: remove todo container {@code bankfake.pumba=true}
 * cujo comando cita o serviço. O Pumba também se encerra sozinho após {@link #LIFETIME}.
 */
public class PumbaFault implements FaultHandler {

    static final String SERVICE = "transfer-service";
    static final Duration LIFETIME = Duration.ofMinutes(10);

    private final FaultMeta meta;
    private final DockerGateway docker;
    private final BiFunction<Map<String, String>, String, List<String>> args;
    private final AtomicReference<String> containerId = new AtomicReference<>();

    PumbaFault(FaultMeta meta, DockerGateway docker, BiFunction<Map<String, String>, String, List<String>> args) {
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
        containerId.set(docker.runPumba(args.apply(params, target), LIFETIME));
    }

    @Override
    public void revert(Map<String, String> params) {
        String id = containerId.getAndSet(null);
        if (id != null) {
            docker.removePumba(id);
        }
        docker.removePumbaTargeting(SERVICE);
    }

    /** packet-loss e network-delay disputam o mesmo qdisc, então conflitam entre si. */
    @Override
    public Set<String> conflictKeys(Map<String, String> params) {
        return Set.of("netem:" + SERVICE);
    }
}
