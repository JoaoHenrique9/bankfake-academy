package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultHandler;
import java.util.Map;
import java.util.Set;

/** Docker {@code stop} no container do serviço; a correção é o {@code start}. */
public class ContainerStopFault implements FaultHandler {

    private final FaultMeta meta;
    private final DockerGateway docker;
    private final String service;

    ContainerStopFault(FaultMeta meta, DockerGateway docker, String service) {
        this.meta = meta;
        this.docker = docker;
        this.service = service;
    }

    @Override
    public FaultDescriptor descriptor() {
        return meta.descriptor();
    }

    @Override
    public void inject(Map<String, String> params) {
        docker.stop(service);
    }

    @Override
    public void revert(Map<String, String> params) {
        docker.start(service);
    }

    @Override
    public Set<String> conflictKeys(Map<String, String> params) {
        return Set.of("container:" + service);
    }
}
