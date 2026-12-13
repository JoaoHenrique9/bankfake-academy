package com.bankfake.ops.store;

import com.bankfake.ops.fault.FaultState;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "active_faults")
public class ActiveFaultEntity {

    @Id
    private String id;

    @Column(name = "fault_id", nullable = false)
    private String faultId;

    @Column(name = "params_json", nullable = false)
    private String paramsJson;

    @Column(name = "started_at", nullable = false)
    private long startedAt;

    @Column(name = "expires_at")
    private Long expiresAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private FaultState state;

    @Column(name = "recovery_json", nullable = false)
    private String recoveryJson;

    protected ActiveFaultEntity() {
    }

    public ActiveFaultEntity(String id, String faultId, String paramsJson, long startedAt, Long expiresAt,
                             FaultState state, String recoveryJson) {
        this.id = id;
        this.faultId = faultId;
        this.paramsJson = paramsJson;
        this.startedAt = startedAt;
        this.expiresAt = expiresAt;
        this.state = state;
        this.recoveryJson = recoveryJson;
    }

    public String getId() { return id; }
    public String getFaultId() { return faultId; }
    public String getParamsJson() { return paramsJson; }
    public long getStartedAt() { return startedAt; }
    public Long getExpiresAt() { return expiresAt; }
    public FaultState getState() { return state; }
    public String getRecoveryJson() { return recoveryJson; }

    public void setState(FaultState state) { this.state = state; }
    public void setRecoveryJson(String recoveryJson) { this.recoveryJson = recoveryJson; }
}
