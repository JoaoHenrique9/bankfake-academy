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
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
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
    static final String DEFAULT_PROJECT = "bankfake";
    static final String PUMBA_LABEL = "bankfake.pumba";
    static final String PUMBA_TARGET_LABEL = "bankfake.pumba.target";
    private static final String SOCKET = "/var/run/docker.sock";

    private final DockerClient docker;
    private final String composeProject;
    private final String pumbaImage;
    private final String tcImage;
    private final boolean checkOnStartup;

    private static final long RECHECK_INTERVAL_MS = TimeUnit.MINUTES.toMillis(5);
    private static final int CHECK_WAIT_SECONDS = 120;
    private static final int PULL_WAIT_SECONDS = 600;

    /** Relógio e executor do re-check em segundo plano; substituíveis nos testes. */
    LongSupplier nowMillis = System::currentTimeMillis;
    Executor backgroundExecutor = r -> {
        Thread t = new Thread(r, "pumba-recheck");
        t.setDaemon(true);
        t.start();
    };
    private final AtomicBoolean checking = new AtomicBoolean();
    private volatile long lastCheckMillis;

    private volatile boolean pumbaAvailable;
    private volatile String pumbaReason = "ainda não verificado";

    public DockerGateway(DockerClient docker,
                         @Value("${ops.compose-project:}") String composeProject,
                         @Value("${ops.pumba.image:gaiaadm/pumba:1.6.0}") String pumbaImage,
                         @Value("${ops.pumba.tc-image:nicolaka/netshoot:v0.13}") String tcImage,
                         @Value("${ops.pumba.check-on-startup:true}") boolean checkOnStartup) {
        this.docker = docker;
        this.composeProject = composeProject == null || composeProject.isBlank() ? DEFAULT_PROJECT : composeProject.trim();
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
        dockerRun("parar o serviço " + service, () -> {
            try {
                docker.stopContainerCmd(c.getId()).withTimeout(10).exec();
            } catch (NotModifiedException e) {
                log.info("Container de {} já estava parado", service);
            } catch (NotFoundException e) {
                log.info("Container de {} sumiu antes do stop", service);
            }
        });
    }

    public void start(String service) {
        Container c = find(service);
        if ("running".equals(c.getState())) {
            log.info("Container de {} já está em execução", service);
            return;
        }
        dockerRun("iniciar o serviço " + service, () -> {
            try {
                docker.startContainerCmd(c.getId()).exec();
            } catch (NotModifiedException e) {
                log.info("Container de {} já estava em execução", service);
            } catch (NotFoundException e) {
                throw new ContainerNotFoundException(service);
            }
        });
    }

    /** Em execução e, se houver healthcheck, saudável. Container inexistente não é saudável. */
    public boolean isHealthy(String service) {
        Container c;
        try {
            c = find(service);
        } catch (ContainerNotFoundException e) {
            return false;
        }
        return dockerCall("inspecionar o serviço " + service, () -> {
            try {
                InspectContainerResponse.ContainerState state =
                        docker.inspectContainerCmd(c.getId()).exec().getState();
                if (state == null || !Boolean.TRUE.equals(state.getRunning())) {
                    return false;
                }
                var health = state.getHealth();
                return health == null || "healthy".equals(health.getStatus());
            } catch (NotFoundException e) {
                return false;
            }
        });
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

    /**
     * Acha o container do serviço <em>neste projeto Compose</em> (filtro no próprio Docker e de novo em memória).
     * Falha fechado: sem container no projeto, {@link ContainerNotFoundException}; mais de um, {@link AdapterException}.
     * Nunca cai para um container de outro projeto: o ops-control roda como root com o socket do Docker.
     */
    Container find(String service) {
        List<Container> all = dockerCall("listar containers de " + service, () ->
                docker.listContainersCmd().withShowAll(true)
                        .withLabelFilter(List.of(SERVICE_LABEL + "=" + service, PROJECT_LABEL + "=" + composeProject))
                        .exec());
        List<Container> matches = all.stream()
                .filter(c -> c.getLabels() != null && service.equals(c.getLabels().get(SERVICE_LABEL))
                        && composeProject.equals(c.getLabels().get(PROJECT_LABEL)))
                .toList();
        if (matches.isEmpty()) {
            throw new ContainerNotFoundException(service);
        }
        if (matches.size() > 1) {
            throw new AdapterException("mais de um container de " + service + " no projeto " + composeProject);
        }
        return matches.get(0);
    }

    /** Converte qualquer falha do docker-java (exceto AdapterException) em AdapterException. */
    private <T> T dockerCall(String action, Supplier<T> call) {
        try {
            return call.get();
        } catch (AdapterException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new AdapterException("falha no Docker ao " + action + ": " + e.getMessage(), e);
        }
    }

    private void dockerRun(String action, Runnable call) {
        dockerCall(action, () -> {
            call.run();
            return null;
        });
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
        return runPumba(args, lifetime, null);
    }

    /**
     * Como {@link #runPumba(List, Duration)}, rotulando o container com {@code bankfake.pumba.target=<serviço>}
     * (nome do serviço do compose) para a limpeza exata em {@link #removePumbaTargeting}.
     */
    public String runPumba(List<String> args, Duration lifetime, String targetService) {
        ensureImage(pumbaImage);
        var host = HostConfig.newHostConfig()
                .withBinds(Bind.parse(SOCKET + ":" + SOCKET))
                .withMemory(32L * 1024 * 1024)
                .withAutoRemove(false);
        Map<String, String> labels = new java.util.HashMap<>();
        labels.put(PUMBA_LABEL, "true");
        labels.put("bankfake.pumba.lifetime", formatDuration(lifetime));
        if (targetService != null) {
            labels.put(PUMBA_TARGET_LABEL, targetService);
        }
        return dockerCall("iniciar o Pumba", () -> {
            var created = docker.createContainerCmd(pumbaImage)
                    .withCmd(new ArrayList<>(args))
                    .withHostConfig(host)
                    .withLabels(labels)
                    .exec();
            docker.startContainerCmd(created.getId()).exec();
            log.info("Pumba {} iniciado: {}", created.getId(), args);
            return created.getId();
        });
    }

    /** Remove o container Pumba, esteja ele rodando ou já terminado; inexistente é sucesso. */
    public void removePumba(String containerId) {
        dockerRun("remover o Pumba " + containerId, () -> {
            try {
                docker.removeContainerCmd(containerId).withForce(true).exec();
            } catch (NotFoundException e) {
                log.info("Container Pumba {} já foi removido", containerId);
            }
        });
    }

    /**
     * Remove todo container Pumba rotulado {@code bankfake.pumba=true} e {@code bankfake.pumba.target=<serviço>}
     * (nome exato do serviço do compose). Rede de segurança para quando o id em memória se perdeu.
     */
    public void removePumbaTargeting(String service) {
        List<Container> pumbas = dockerCall("listar containers Pumba", () ->
                docker.listContainersCmd().withShowAll(true)
                        .withLabelFilter(List.of(PUMBA_LABEL + "=true", PUMBA_TARGET_LABEL + "=" + service)).exec());
        pumbas.stream()
                .filter(c -> c.getLabels() != null && "true".equals(c.getLabels().get(PUMBA_LABEL))
                        && service.equals(c.getLabels().get(PUMBA_TARGET_LABEL)))
                .forEach(c -> removePumba(c.getId()));
    }

    /** Disponibilidade do Pumba; se indisponível, pode disparar um novo check em segundo plano (no máx. a cada 5 min). */
    public boolean pumbaAvailable() {
        if (!pumbaAvailable) {
            maybeRecheck();
        }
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

    private void maybeRecheck() {
        long last = lastCheckMillis;
        if (!checkOnStartup || last == 0 || nowMillis.getAsLong() - last < RECHECK_INTERVAL_MS) {
            return;
        }
        if (checking.get()) {
            return;
        }
        try {
            backgroundExecutor.execute(this::checkPumba);
        } catch (RuntimeException e) {
            log.warn("Não foi possível agendar o re-check do Pumba", e);
        }
    }

    /** Roda {@code netem delay 1ms --duration 2s} contra o próprio ops-control e guarda o resultado. */
    void checkPumba() {
        if (!checking.compareAndSet(false, true)) {
            return;
        }
        lastCheckMillis = nowMillis.getAsLong();
        String id = null;
        try {
            ensureImage(pumbaImage);
            ensureImage(tcImage);
            String self = selfContainerName();
            id = runPumba(netemDelayArgs(Duration.ofSeconds(2), 1, 0, self), Duration.ofSeconds(2));
            Integer exit = awaitExit(id);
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
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            pumbaAvailable = false;
            pumbaReason = "o Pumba não pôde rodar: " + e.getMessage();
            log.warn("Pumba indisponível: {}", pumbaReason);
        } finally {
            lastCheckMillis = nowMillis.getAsLong();
            checking.set(false);
            if (id != null) {
                try {
                    removePumba(id);
                } catch (RuntimeException e) {
                    log.warn("Não foi possível remover o Pumba de verificação {}", id, e);
                }
            }
        }
    }

    private Integer awaitExit(String id) {
        return dockerCall("aguardar o Pumba " + id, () -> {
            try (var callback = docker.waitContainerCmd(id).start()) {
                return callback.awaitStatusCode(CHECK_WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (java.io.IOException e) {
                throw new AdapterException("falha ao fechar a espera do Pumba " + id, e);
            }
        });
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

    /** Garante a imagem localmente; baixa se faltar e falha com motivo claro se o pull não completar. */
    private void ensureImage(String image) {
        boolean present = dockerCall("inspecionar a imagem " + image, () -> {
            try {
                docker.inspectImageCmd(image).exec();
                return true;
            } catch (NotFoundException e) {
                return false;
            }
        });
        if (present) {
            return;
        }
        log.info("Baixando a imagem {}", image);
        boolean done = dockerCall("baixar a imagem " + image, () -> {
            try (var callback = docker.pullImageCmd(image).start()) {
                return callback.awaitCompletion(PULL_WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new AdapterException("interrompido ao baixar " + image, ie);
            } catch (java.io.IOException e) {
                throw new AdapterException("falha ao fechar o download de " + image, e);
            }
        });
        if (!done) {
            throw new AdapterException("o download da imagem " + image + " não terminou em "
                    + PULL_WAIT_SECONDS + "s");
        }
    }
}
