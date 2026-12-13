package com.bankfake.ops.store;

import com.bankfake.ops.fault.FaultState;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ActiveFaultRepository extends JpaRepository<ActiveFaultEntity, String> {

    List<ActiveFaultEntity> findByStateInOrderByStartedAt(Collection<FaultState> states);

    List<ActiveFaultEntity> findByStateAndExpiresAtLessThanEqualOrderByStartedAt(FaultState state, long expiresAt);
}
