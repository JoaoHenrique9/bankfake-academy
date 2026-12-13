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
        verify(list, atLeastOnce()).withLabelFilter(List.of("com.docker.compose.service=postgres"));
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

        assertThatCode(() -> gateway.removePumba("gone")).doesNotThrowAnyException();
    }

    @Test
    void pumbaUnavailableUntilChecked() {
        assertThat(gateway.pumbaAvailable()).isFalse();
        assertThat(gateway.pumbaUnavailableReason()).isNotBlank();
    }
}
