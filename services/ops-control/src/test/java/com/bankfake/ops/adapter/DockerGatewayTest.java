package com.bankfake.ops.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.command.InspectContainerCmd;
import com.github.dockerjava.api.command.ListContainersCmd;
import com.github.dockerjava.api.command.RemoveContainerCmd;
import com.github.dockerjava.api.command.StartContainerCmd;
import com.github.dockerjava.api.command.StopContainerCmd;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Container;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.command.InspectImageCmd;
import com.github.dockerjava.api.command.PullImageCmd;
import com.github.dockerjava.api.command.WaitContainerCmd;
import com.github.dockerjava.api.command.WaitContainerResultCallback;
import com.github.dockerjava.api.command.PullImageResultCallback;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.InternalServerErrorException;
import com.github.dockerjava.api.exception.NotModifiedException;
import com.github.dockerjava.api.exception.DockerClientException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.times;

class DockerGatewayTest {

    DockerClient docker = mock(DockerClient.class);
    ListContainersCmd list = mock(ListContainersCmd.class, RETURNS_SELF);
    DockerGateway gateway;

    @BeforeEach
    void setUp() {
        when(docker.listContainersCmd()).thenReturn(list);
        gateway = new DockerGateway(docker, "bankfake", "gaiaadm/pumba:1.6.0", "nicolaka/netshoot:v0.13", false);
    }

    private Container container(String id, String service, String project, String state) {
        Container c = mock(Container.class);
        when(c.getId()).thenReturn(id);
        when(c.getState()).thenReturn(state);
        when(c.getNames()).thenReturn(new String[] {"/" + project + "-" + service + "-1"});
        when(c.getLabels()).thenReturn(Map.of(
                "com.docker.compose.service", service, "com.docker.compose.project", project));
        return c;
    }

    private void containers(Container... cs) {
        when(list.exec()).thenReturn(List.of(cs));
    }

    @Test
    void findsContainerByComposeServiceLabel() {
        containers(
                container("other", "postgres", "outro", "running"),
                container("mine", "postgres", "bankfake", "running"),
                container("redis1", "redis", "bankfake", "running"));

        assertThat(gateway.find("postgres").getId()).isEqualTo("mine");
        assertThat(gateway.containerName("postgres")).isEqualTo("bankfake-postgres-1");
        verify(list, atLeastOnce()).withShowAll(true);
        verify(list, atLeastOnce()).withLabelFilter(
                List.of("com.docker.compose.service=postgres", "com.docker.compose.project=bankfake"));
    }

    @Test
    void failsClosedWhenOnlyAnotherComposeProjectHasTheService() {
        containers(container("other", "postgres", "outro", "running"));

        assertThatThrownBy(() -> gateway.find("postgres")).isInstanceOf(ContainerNotFoundException.class);
        assertThatThrownBy(() -> gateway.stop("postgres")).isInstanceOf(ContainerNotFoundException.class);
        verify(docker, never()).stopContainerCmd(anyString());
    }

    @Test
    void failsClosedWhenMoreThanOneContainerMatchesTheProject() {
        containers(
                container("a", "postgres", "bankfake", "running"),
                container("b", "postgres", "bankfake", "exited"));

        assertThatThrownBy(() -> gateway.find("postgres"))
                .isInstanceOf(AdapterException.class)
                .hasMessageContaining("mais de um container");
    }

    @Test
    void blankComposeProjectDefaultsToBankfake() {
        gateway = new DockerGateway(docker, "", "gaiaadm/pumba:1.6.0", "nicolaka/netshoot:v0.13", false);
        containers(container("other", "postgres", "outro", "running"),
                container("mine", "postgres", "bankfake", "running"));

        assertThat(gateway.find("postgres").getId()).isEqualTo("mine");
    }

    @Test
    void stopAlreadyStoppedIsNoop() {
        containers(container("pg", "postgres", "bankfake", "exited"));

        assertThatCode(() -> gateway.stop("postgres")).doesNotThrowAnyException();
        verify(docker, never()).stopContainerCmd(anyString());
    }

    @Test
    void stopRunningStopsContainer() {
        containers(container("pg", "postgres", "bankfake", "running"));
        StopContainerCmd stop = mock(StopContainerCmd.class, RETURNS_SELF);
        when(docker.stopContainerCmd("pg")).thenReturn(stop);

        gateway.stop("postgres");

        verify(stop).exec();
    }

    @Test
    void startMissingContainerThrowsNotFound() {
        containers();

        assertThatThrownBy(() -> gateway.start("postgres")).isInstanceOf(ContainerNotFoundException.class);
    }

    @Test
    void startStoppedContainerStartsIt() {
        containers(container("pg", "postgres", "bankfake", "exited"));
        StartContainerCmd start = mock(StartContainerCmd.class, RETURNS_SELF);
        when(docker.startContainerCmd("pg")).thenReturn(start);

        gateway.start("postgres");

        verify(start).exec();
    }

    @Test
    void healthRequiresRunningAndHealthyWhenHealthcheckExists() {
        containers(
                container("pg", "postgres", "bankfake", "running"),
                container("rd", "redis", "bankfake", "running"));
        InspectContainerResponse pg = mock(InspectContainerResponse.class, RETURNS_DEEP_STUBS);
        when(pg.getState().getRunning()).thenReturn(true);
        when(pg.getState().getHealth().getStatus()).thenReturn("starting");
        InspectContainerCmd inspect = mock(InspectContainerCmd.class);
        when(inspect.exec()).thenReturn(pg);
        when(docker.inspectContainerCmd("pg")).thenReturn(inspect);

        assertThat(gateway.isHealthy("postgres")).isFalse();
        assertThat(gateway.isHealthy("fantasma")).isFalse();
        assertThat(gateway.allHealthy(Set.of("postgres"))).isFalse();
    }

    @Test
    void pumbaArgsForLoss() {
        assertThat(gateway.netemLossArgs(Duration.ofMinutes(10), 30, "bankfake-transfer-service-1"))
                .containsExactly("netem", "--duration", "10m", "--tc-image", "nicolaka/netshoot:v0.13",
                        "loss", "--percent", "30", "bankfake-transfer-service-1");
        assertThat(gateway.netemDelayArgs(Duration.ofSeconds(90), 500, 100, "t"))
                .containsExactly("netem", "--duration", "90s", "--tc-image", "nicolaka/netshoot:v0.13",
                        "delay", "--time", "500", "--jitter", "100", "t");
    }

    @Test
    void removeMissingPumbaIsNoop() {
        RemoveContainerCmd rm = mock(RemoveContainerCmd.class, RETURNS_SELF);
        when(docker.removeContainerCmd("gone")).thenReturn(rm);
        when(rm.exec()).thenThrow(new NotFoundException("no such container"));
        stubStop("gone");

        assertThatCode(() -> gateway.removePumba("gone")).doesNotThrowAnyException();

        StopContainerCmd stop = stubStop("gone");
        when(stop.exec()).thenThrow(new NotFoundException("no such container"));
        assertThatCode(() -> gateway.removePumba("gone")).doesNotThrowAnyException();
    }

    private StopContainerCmd stubStop(String id) {
        StopContainerCmd stop = mock(StopContainerCmd.class, RETURNS_SELF);
        when(docker.stopContainerCmd(id)).thenReturn(stop);
        return stop;
    }

    /** O Pumba só desfaz a regra ao receber SIGTERM: um rm -f direto deixava a rede com a falha para sempre. */
    @Test
    void removePumbaStopsItBeforeRemoving() {
        StopContainerCmd stop = stubStop("p1");
        RemoveContainerCmd rm = mock(RemoveContainerCmd.class, RETURNS_SELF);
        when(docker.removeContainerCmd("p1")).thenReturn(rm);

        gateway.removePumba("p1");

        var order = org.mockito.Mockito.inOrder(stop, rm);
        order.verify(stop).exec();
        order.verify(rm).exec();
    }

    @Test
    void removePumbaRemovesOneThatAlreadyExited() {
        when(stubStop("p1").exec()).thenThrow(new NotModifiedException("já parado"));
        RemoveContainerCmd rm = mock(RemoveContainerCmd.class, RETURNS_SELF);
        when(docker.removeContainerCmd("p1")).thenReturn(rm);

        gateway.removePumba("p1");

        verify(rm).exec();
    }

    // ---- limpeza da regra de rede ----

    @Test
    void clearNetemRunsInsideTheTargetNetworkAndRemovesTheHelper() {
        stubRun(0);
        containers(container("tx", "transfer-service", "bankfake", "running"));

        gateway.clearNetem("transfer-service");

        verify(docker).createContainerCmd("nicolaka/netshoot:v0.13");
        var host = org.mockito.ArgumentCaptor.forClass(com.github.dockerjava.api.model.HostConfig.class);
        verify(docker.createContainerCmd("x")).withHostConfig(host.capture());
        assertThat(host.getValue().getNetworkMode()).isEqualTo("container:tx");
        verify(docker).removeContainerCmd("pumba1");
    }

    @Test
    void clearNetemFailsWhenTheRuleSurvivesAndStillRemovesTheHelper() {
        stubRun(1);
        containers(container("tx", "transfer-service", "bankfake", "running"));

        assertThatThrownBy(() -> gateway.clearNetem("transfer-service"))
                .isInstanceOf(AdapterException.class)
                .hasMessageContaining("não foi desfeita");
        verify(docker).removeContainerCmd("pumba1");
    }

    @Test
    void clearNetemFailsWhenTheHelperDoesNotFinish() {
        stubRun(null);
        containers(container("tx", "transfer-service", "bankfake", "running"));

        assertThatThrownBy(() -> gateway.clearNetem("transfer-service")).isInstanceOf(AdapterException.class);
    }

    @Test
    void clearNetemSkipsStoppedOrMissingTarget() {
        containers(container("tx", "transfer-service", "bankfake", "exited"));
        gateway.clearNetem("transfer-service");
        containers();
        gateway.clearNetem("transfer-service");

        verify(docker, never()).createContainerCmd(anyString());
    }

    @Test
    void removePumbaTargetingMatchesTargetLabelExactly() {
        Container mine = mock(Container.class);
        when(mine.getId()).thenReturn("p1");
        when(mine.getLabels()).thenReturn(Map.of("bankfake.pumba", "true", "bankfake.pumba.target", "transfer-service"));
        Container extra = mock(Container.class);
        when(extra.getId()).thenReturn("p2");
        when(extra.getLabels()).thenReturn(
                Map.of("bankfake.pumba", "true", "bankfake.pumba.target", "transfer-service-extra"));
        when(list.exec()).thenReturn(List.of(mine, extra));
        RemoveContainerCmd rm = mock(RemoveContainerCmd.class, RETURNS_SELF);
        when(docker.removeContainerCmd("p1")).thenReturn(rm);
        stubStop("p1");

        gateway.removePumbaTargeting("transfer-service");

        verify(docker).removeContainerCmd("p1");
        verify(docker, never()).removeContainerCmd("p2");
        verify(list).withLabelFilter(List.of("bankfake.pumba=true", "bankfake.pumba.target=transfer-service"));
    }

    @Test
    void pumbaUnavailableUntilChecked() {
        assertThat(gateway.pumbaAvailable()).isFalse();
        assertThat(gateway.pumbaUnavailableReason()).isNotBlank();
    }

    // ---- mapeamento de exceções do docker-java ----

    @Test
    void conflictOnStopIsMappedToAdapterException() {
        containers(container("pg", "postgres", "bankfake", "running"));
        StopContainerCmd stop = mock(StopContainerCmd.class, RETURNS_SELF);
        when(docker.stopContainerCmd("pg")).thenReturn(stop);
        when(stop.exec()).thenThrow(new ConflictException("conflito"));

        assertThatThrownBy(() -> gateway.stop("postgres"))
                .isExactlyInstanceOf(AdapterException.class)
                .hasCauseInstanceOf(ConflictException.class);
    }

    @Test
    void serverErrorOnStartIsMappedToAdapterException() {
        containers(container("pg", "postgres", "bankfake", "exited"));
        StartContainerCmd start = mock(StartContainerCmd.class, RETURNS_SELF);
        when(docker.startContainerCmd("pg")).thenReturn(start);
        when(start.exec()).thenThrow(new InternalServerErrorException("boom"));

        assertThatThrownBy(() -> gateway.start("postgres"))
                .isExactlyInstanceOf(AdapterException.class)
                .hasCauseInstanceOf(InternalServerErrorException.class);
    }

    @Test
    void notModifiedOnStopAndStartStaysNoop() {
        containers(container("pg", "postgres", "bankfake", "running"));
        StopContainerCmd stop = mock(StopContainerCmd.class, RETURNS_SELF);
        when(docker.stopContainerCmd("pg")).thenReturn(stop);
        when(stop.exec()).thenThrow(new NotModifiedException("já parado"));
        assertThatCode(() -> gateway.stop("postgres")).doesNotThrowAnyException();

        containers(container("pg", "postgres", "bankfake", "exited"));
        StartContainerCmd start = mock(StartContainerCmd.class, RETURNS_SELF);
        when(docker.startContainerCmd("pg")).thenReturn(start);
        when(start.exec()).thenThrow(new NotModifiedException("já iniciado"));
        assertThatCode(() -> gateway.start("postgres")).doesNotThrowAnyException();
    }

    @Test
    void transportFailureOnListIsMappedToAdapterException() {
        when(list.exec()).thenThrow(new RuntimeException("socket ausente"));

        assertThatThrownBy(() -> gateway.find("postgres"))
                .isExactlyInstanceOf(AdapterException.class)
                .hasMessageContaining("socket ausente");
        assertThatThrownBy(() -> gateway.isHealthy("postgres")).isExactlyInstanceOf(AdapterException.class);
    }

    @Test
    void clientFailureOnInspectAndRemoveIsMapped() {
        containers(container("pg", "postgres", "bankfake", "running"));
        InspectContainerCmd inspect = mock(InspectContainerCmd.class);
        when(inspect.exec()).thenThrow(new DockerClientException("falha"));
        when(docker.inspectContainerCmd("pg")).thenReturn(inspect);
        assertThatThrownBy(() -> gateway.isHealthy("postgres")).isExactlyInstanceOf(AdapterException.class);

        RemoveContainerCmd rm = mock(RemoveContainerCmd.class, RETURNS_SELF);
        when(docker.removeContainerCmd("x")).thenReturn(rm);
        stubStop("x");
        when(rm.exec()).thenThrow(new InternalServerErrorException("boom"));
        assertThatThrownBy(() -> gateway.removePumba("x")).isExactlyInstanceOf(AdapterException.class);
    }

    @Test
    void missingContainerStaysContainerNotFound() {
        containers();
        assertThatThrownBy(() -> gateway.stop("postgres")).isInstanceOf(ContainerNotFoundException.class);
    }

    // ---- verificação do Pumba ----

    private PullImageResultCallback stubImages(boolean pullCompletes) throws Exception {
        InspectImageCmd inspectImage = mock(InspectImageCmd.class);
        when(docker.inspectImageCmd(anyString())).thenReturn(inspectImage);
        when(inspectImage.exec()).thenThrow(new NotFoundException("sem imagem"));
        PullImageCmd pull = mock(PullImageCmd.class);
        PullImageResultCallback cb = mock(PullImageResultCallback.class);
        when(docker.pullImageCmd(anyString())).thenReturn(pull);
        when(pull.start()).thenReturn(cb);
        when(cb.awaitCompletion(anyLong(), any(TimeUnit.class))).thenReturn(pullCompletes);
        return cb;
    }

    private WaitContainerResultCallback stubRun(Integer exit) {
        if (docker.inspectImageCmd("qualquer") == null) {
            when(docker.inspectImageCmd(anyString())).thenReturn(mock(InspectImageCmd.class)); // imagem já presente
        }
        containers(container("self", "ops-control", "bankfake", "running"));
        CreateContainerCmd create = mock(CreateContainerCmd.class, RETURNS_SELF);
        CreateContainerResponse created = mock(CreateContainerResponse.class);
        when(created.getId()).thenReturn("pumba1");
        when(create.exec()).thenReturn(created);
        when(docker.createContainerCmd(anyString())).thenReturn(create);
        StartContainerCmd start = mock(StartContainerCmd.class, RETURNS_SELF);
        when(docker.startContainerCmd("pumba1")).thenReturn(start);
        WaitContainerCmd wait = mock(WaitContainerCmd.class);
        WaitContainerResultCallback cb = mock(WaitContainerResultCallback.class);
        when(docker.waitContainerCmd("pumba1")).thenReturn(wait);
        when(wait.start()).thenReturn(cb);
        when(cb.awaitStatusCode(anyLong(), any(TimeUnit.class))).thenReturn(exit);
        RemoveContainerCmd rm = mock(RemoveContainerCmd.class, RETURNS_SELF);
        when(docker.removeContainerCmd("pumba1")).thenReturn(rm);
        stubStop("pumba1");
        return cb;
    }

    @Test
    void checkPrePullsBothImagesAndMarksAvailable() throws Exception {
        PullImageResultCallback pullCb = stubImages(true);
        WaitContainerResultCallback waitCb = stubRun(0);

        gateway.checkPumba();

        assertThat(gateway.pumbaAvailable()).isTrue();
        verify(docker, atLeastOnce()).pullImageCmd("gaiaadm/pumba:1.6.0");
        verify(docker, atLeastOnce()).pullImageCmd("nicolaka/netshoot:v0.13");
        verify(pullCb, atLeastOnce()).close();
        verify(waitCb).awaitStatusCode(120, TimeUnit.SECONDS);
        verify(waitCb).close();
    }

    @Test
    void checkReportsClearReasonWhenPullDoesNotComplete() throws Exception {
        stubImages(false);

        gateway.checkPumba();

        assertThat(gateway.pumbaAvailable()).isFalse();
        assertThat(gateway.pumbaUnavailableReason()).contains("gaiaadm/pumba:1.6.0").contains("não terminou");
        verify(docker, never()).createContainerCmd(anyString());
    }

    @Test
    void checkReportsNonZeroExit() throws Exception {
        stubImages(true);
        stubRun(1);

        gateway.checkPumba();

        assertThat(gateway.pumbaAvailable()).isFalse();
        assertThat(gateway.pumbaUnavailableReason()).contains("código 1");
    }

    @Test
    void unavailablePumbaIsRecheckedInBackgroundAtMostEveryFiveMinutes() throws Exception {
        gateway = new DockerGateway(docker, "bankfake", "gaiaadm/pumba:1.6.0", "nicolaka/netshoot:v0.13", true);
        AtomicLong now = new AtomicLong(1_000);
        gateway.nowMillis = now::get;
        java.util.List<Runnable> queued = new java.util.ArrayList<>();
        gateway.backgroundExecutor = queued::add;
        stubImages(true);
        stubRun(1);

        assertThat(gateway.pumbaAvailable()).isFalse();   // nunca verificado: sem re-check
        assertThat(queued).isEmpty();

        gateway.checkPumba();                              // startup falha
        now.addAndGet(60_000);
        gateway.pumbaAvailable();
        assertThat(queued).isEmpty();                      // < 5 min

        now.addAndGet(5 * 60_000);
        gateway.pumbaAvailable();
        assertThat(queued).hasSize(1);                     // >= 5 min: agenda

        stubRun(0);
        queued.get(0).run();
        assertThat(gateway.pumbaAvailable()).isTrue();
        assertThat(queued).hasSize(1);                     // disponível: nada novo
    }

    @Test
    void projectContainersReadsStateAndHealth() {
        Container pg = container("pg", "postgres", "bankfake", "running");
        when(pg.getStatus()).thenReturn("Up 3 minutes (healthy)");
        Container kafka = container("kf", "kafka", "bankfake", "running");
        when(kafka.getStatus()).thenReturn("Up 2 seconds (health: starting)");
        Container redis = container("rd", "redis", "bankfake", "exited");
        when(redis.getStatus()).thenReturn("Exited (0) 5 seconds ago");
        Container other = container("x", "account-service", "outro", "running");
        containers(pg, kafka, redis, other);

        assertThat(gateway.projectContainers()).containsOnly(
                Map.entry("postgres", new DockerGateway.ContainerStatus("pg", "running", "healthy")),
                Map.entry("kafka", new DockerGateway.ContainerStatus("kf", "running", "starting")),
                Map.entry("redis", new DockerGateway.ContainerStatus("rd", "exited", null)));
    }

    @Test
    void usageComputesCpuAndSubtractsPageCache() throws Exception {
        // 0,5 núcleo de 4: 50 ms de CPU em 400 ms de sistema somado
        var sample = new com.fasterxml.jackson.databind.ObjectMapper().readValue("""
                {"cpu_stats":{"cpu_usage":{"total_usage":150000000},"system_cpu_usage":1400000000,"online_cpus":4},
                 "precpu_stats":{"cpu_usage":{"total_usage":100000000},"system_cpu_usage":1000000000,"online_cpus":4},
                 "memory_stats":{"usage":209715200,"limit":469762048,"stats":{"inactive_file":104857600}}}
                """, com.github.dockerjava.api.model.Statistics.class);

        assertThat(DockerGateway.usageOf(sample)).contains(new DockerGateway.ContainerUsage(50.0, 100.0, 448.0));
        assertThat(DockerGateway.usageOf(null)).isEmpty();
        assertThat(DockerGateway.usageOf(new com.github.dockerjava.api.model.Statistics())).isEmpty();
    }
}
