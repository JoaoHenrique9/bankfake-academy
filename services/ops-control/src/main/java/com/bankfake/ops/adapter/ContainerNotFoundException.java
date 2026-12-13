package com.bankfake.ops.adapter;

/** Nenhum container tem o rótulo com.docker.compose.service pedido. */
public class ContainerNotFoundException extends AdapterException {
    public ContainerNotFoundException(String service) {
        super("container do serviço '" + service + "' não encontrado");
    }
}
