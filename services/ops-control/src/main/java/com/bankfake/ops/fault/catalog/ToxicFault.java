package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.ToxiproxyClient;
import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultHandler;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Toxic do Toxiproxy num proxy ({@code postgres}, {@code redis} ou {@code external-bank}). */
public class ToxicFault implements FaultHandler {

    private final FaultMeta meta;
    private final ToxiproxyClient toxiproxy;
    private final String proxy;
    private final String type;
    private final Function<Map<String, String>, Map<String, Object>> attributes;

    ToxicFault(FaultMeta meta, ToxiproxyClient toxiproxy, String proxy, String type,
               Function<Map<String, String>, Map<String, Object>> attributes) {
        this.meta = meta;
        this.toxiproxy = toxiproxy;
        this.proxy = proxy;
        this.type = type;
        this.attributes = attributes;
    }

    @Override
    public FaultDescriptor descriptor() {
        return meta.descriptor();
    }

    /** O nome do toxic é o id da falha, então a reversão remove exatamente o que foi criado. */
    @Override
    public void inject(Map<String, String> params) {
        toxiproxy.addToxic(proxy, meta.id(), type, attributes.apply(params));
    }

    @Override
    public void revert(Map<String, String> params) {
        toxiproxy.removeToxic(proxy, meta.id());
    }

    @Override
    public Set<String> conflictKeys(Map<String, String> params) {
        return Set.of("toxic:" + proxy);
    }
}
