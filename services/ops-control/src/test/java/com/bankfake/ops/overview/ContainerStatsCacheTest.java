package com.bankfake.ops.overview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bankfake.ops.adapter.AdapterException;
import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.adapter.DockerGateway.ContainerUsage;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ContainerStatsCacheTest {

    @Test
    void forgetsContainersThatStoppedOrFailedToAnswer() {
        DockerGateway docker = mock(DockerGateway.class);
        ContainerUsage usage = new ContainerUsage(1, 2, 3);
        when(docker.usage("a")).thenReturn(Optional.of(usage));
        when(docker.usage("b")).thenReturn(Optional.of(usage)).thenThrow(new AdapterException("x"));
        when(docker.usage("c")).thenReturn(Optional.of(usage));
        var cache = new ContainerStatsCache(docker, Clock.systemUTC());

        cache.refresh(List.of("a", "b", "c"));
        assertThat(cache.get("c")).contains(usage);

        cache.refresh(List.of("a", "b"));
        assertThat(cache.get("a")).contains(usage);
        assertThat(cache.get("b")).isEmpty();
        assertThat(cache.get("c")).isEmpty();
    }
}
