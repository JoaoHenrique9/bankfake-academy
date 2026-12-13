package com.bankfake.ops.adapter;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.exception.NotModifiedException;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.HostConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/** Acesso ao Docker Engine pelo socket: parar/iniciar serviços e rodar containers Pumba. */
@Component
public class DockerGateway {

    private static final Logger log = LoggerFactory.getLogger(DockerGateway.class);
    static final String SERVICE_LABEL = "com.docker.compose.service";
    static final String PROJECT_LABEL = "com.docker.compose.project";
    static final String PUMBA_LABEL = "bankfake.pumba";
    private static final String SOCKET = "/var/run/docker.sock";

    private final DockerClient docker;
    private final String composeProject;
    private final String pumbaImage;
    private final String tcImage;
    private final boolean checkOnStartup;

    private volatile boolean pumbaAvailable;
    private volatile String pumbaReason = "ainda não verificado";

    public DockerGateway(DockerClient docker,
                         @Value("${ops.compose-project:}") String composeProject,
                         @Value("${ops.pumba.image:gaiaadm/pumba:1.6.0}") String pumbaImage,
                         @Value("${ops.pumba.tc-image:nicolaka/netshoot:v0.13}") String tcImage,
                         @Value("${ops.pumba.check-on-startup:true}") boolean checkOnStartup) {
        this.docker = docker;
        this.composeProject = composeProject;
        this.pumbaImage = pumbaImage;
        this.tcImage = tcImage;
        this.checkOnStartup = checkOnStartup;
    }

    // ---- serviços ----

    public void stop(String service) {
        Container c = find(service);
        if (!"running".equals(c.getState()) && !"restarting".equals(c.getState())) {
            log.info("Container de {} já está parado ({})", service, c.getState());
            return;
        }
        try {
            docker.stopContainerCmd(c.getId()).withTimeout(10).exec();
        } catch (NotModifiedException e) {
            log.info("Container de {} já estava parado", service);
        } catch (NotFoundException e) {
            log.info("Container de {} sumiu antes do stop", service);
        }
    }

    public void start(String service) {
        Container c = find(service);
        if ("running".equals(c.getState())) {
            log.info("Container de {} já está em execução", service);
            return;
        }
        try {
            docker.startContainerCmd(c.getId()).exec();
        } catch (NotModifiedException e) {
            log.info("Container de {} já estava em execução", service);
        } catch (NotFoundException e) {
            throw new ContainerNotFoundException(service);
        }
    }

    /** Em execução e, se houver healthcheck, saudável. Container inexistente não é saudável. */
    public boolean isHealthy(String service) {
        Container c;
        try {
            c = find(service);
        } catch (ContainerNotFoundException e) {
            return false;
        }
        try {
            InspectContainerResponse.ContainerState state = docker.inspectContainerCmd(c.getId()).exec().getState();
            if (state == null || !Boolean.TRUE.equals(state.getRunning())) {
                return false;
            }
            var health = state.getHealth();
            return health == null || "healthy".equals(health.getStatus());
        } catch (NotFoundException e) {
            return false;
        }
    }

    public boolean allHealthy(Set<String> services) {
        return services.stream().allMatch(this::isHealthy);
    }

    /** Nome do container (sem a barra inicial), usado como alvo do Pumba. */
    public String containerName(String service) {
        Container c = find(service);
        String[] names = c.getNames();
        if (names == null || names.length == 0) {
            return c.getId();
        }
        return names[0].startsWith("/") ? names[0].substring(1) : names[0];
    }

    Container find(String service) {
        List<Container> all = docker.listContainersCmd().withShowAll(true)
                .withLabelFilter(List.of(SERVICE_LABEL + "=" + service)).exec();
        List<Container> matches = all.stream()
                .filter(c -> c.getLabels() != null && service.equals(c.getLabels().get(SERVICE_LABEL)))
                .toList();
        if (matches.isEmpty()) {
            throw new ContainerNotFoundException(service);
        }
        if (matches.size() > 1 && composeProject != null && !composeProject.isBlank()) {
            return matches.stream()
                    .filter(c -> composeProject.equals(c.getLabels().get(PROJECT_LABEL)))
                    .findFirst().orElse(matches.get(0));
        }
        return matches.get(0);
    }

    // ---- Pumba ----

    /** Argumentos do {@code netem loss}: {@code netem --duration 10m --tc-image <img> loss --percent 30 <alvo>}. */
    public List<String> netemLossArgs(Duration duration, int percent, String target) {
        return List.of("netem", "--duration", formatDuration(duration), "--tc-image", tcImage,
                "loss", "--percent", String.valueOf(percent), target);
    }

    public List<String> netemDelayArgs(Duration duration, long timeMs, long jitterMs, String target) {
        return List.of("netem", "--duration", formatDuration(duration), "--tc-image", tcImage,
                "delay", "--time", String.valueOf(timeMs), "--jitter", String.valueOf(jitterMs), target);
    }

    static String formatDuration(Duration d) {
        long seconds = Math.max(1, d.toSeconds());
        return seconds % 60 == 0 ? (seconds / 60) + "m" : seconds + "s";
    }

    /**
     * Cria e inicia um container Pumba (socket montado, 32m, sem auto-remove) e devolve o id.
     *
     * @param lifetime duração esperada, registrada no rótulo {@code bankfake.pumba.lifetime}
     */
    public String runPumba(List<String> args, Duration lifetime) {
        ensurePumbaImage();
        var host = HostConfig.newHostConfig()
                .withBinds(Bind.parse(SOCKET + ":" + SOCKET))
                .withMemory(32L * 1024 * 1024)
                .withAutoRemove(false);
        var created = docker.createContainerCmd(pumbaImage)
                .withCmd(new ArrayList<>(args))
                .withHostConfig(host)
                .withLabels(Map.of(PUMBA_LABEL, "true", "bankfake.pumba.lifetime", formatDuration(lifetime)))
                .exec();
        docker.startContainerCmd(created.getId()).exec();
        log.info("Pumba {} iniciado: {}", created.getId(), args);
        return created.getId();
    }

    /** Remove o container Pumba, esteja ele rodando ou já terminado; inexistente é sucesso. */
    public void removePumba(String containerId) {
        try {
            docker.removeContainerCmd(containerId).withForce(true).exec();
        } catch (NotFoundException e) {
            log.info("Container Pumba {} já foi removido", containerId);
        }
    }

    public boolean pumbaAvailable() {
        return pumbaAvailable;
    }

    public String pumbaUnavailableReason() {
        return pumbaAvailable ? null : pumbaReason;
    }

    @Async
    @EventListener(ApplicationReadyEvent.class)
    public void checkPumbaOnStartup() {
        if (checkOnStartup) {
            checkPumba();
        }
    }

    /** Roda {@code netem delay 1ms --duration 2s} contra o próprio ops-control e guarda o resultado. */
    void checkPumba() {
        String id = null;
        try {
            String self = selfContainerName();
            id = runPumba(netemDelayArgs(Duration.ofSeconds(2), 1, 0, self), Duration.ofSeconds(2));
            Integer exit = docker.waitContainerCmd(id).start()
                    .awaitStatusCode(30, TimeUnit.SECONDS);
            if (exit != null && exit == 0) {
                pumbaAvailable = true;
                pumbaReason = null;
                log.info("Pumba disponível");
            } else {
                pumbaAvailable = false;
                pumbaReason = "o Pumba terminou com código " + exit;
                log.warn("Pumba indisponível: {}", pumbaReason);
            }
        } catch (Exception e) {
            pumbaAvailable = false;
            pumbaReason = "o Pumba não pôde rodar: " + e.getMessage();
            log.warn("Pumba indisponível: {}", pumbaReason);
        } finally {
            if (id != null) {
                try {
                    removePumba(id);
                } catch (RuntimeException e) {
                    log.warn("Não foi possível remover o Pumba de verificação {}", id, e);
                }
            }
        }
    }

    private String selfContainerName() {
        try {
            return containerName("ops-control");
        } catch (ContainerNotFoundException e) {
            String host = System.getenv("HOSTNAME");
            if (host == null || host.isBlank()) {
                throw e;
            }
            return host;
        }
    }

    private void ensurePumbaImage() {
        try {
            docker.inspectImageCmd(pumbaImage).exec();
        } catch (NotFoundException e) {
            log.info("Baixando a imagem {}", pumbaImage);
            try {
                docker.pullImageCmd(pumbaImage).start().awaitCompletion(120, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new AdapterException("interrompido ao baixar " + pumbaImage, ie);
            }
        }
    }
}
