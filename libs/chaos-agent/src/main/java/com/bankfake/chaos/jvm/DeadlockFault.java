package com.bankfake.chaos.jvm;

import com.bankfake.chaos.JvmFault;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deadlock real no Postgres: duas threads travam as contas de caos A→B e B→A (200 ms entre os locks), em laço.
 * O Postgres aborta uma delas com SQLSTATE 40P01, que é registrado e contado em {@code bankfake.chaos.deadlocks}.
 */
public class DeadlockFault implements JvmFault {

    public static final String ACCOUNT_A = "00000000-0000-0000-0000-0000000c4a01";
    public static final String ACCOUNT_B = "00000000-0000-0000-0000-0000000c4a02";
    static final String DEADLOCK_SQLSTATE = "40P01";
    private static final long LOCK_GAP_MS = 200;
    private static final Pattern SAFE_TABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    private static final Logger log = LoggerFactory.getLogger(DeadlockFault.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final String table;
    private final Counter deadlocks;
    private final List<Thread> threads = new ArrayList<>();

    public DeadlockFault(JdbcTemplate jdbc, TransactionTemplate tx, String table, MeterRegistry meters) {
        if (!SAFE_TABLE.matcher(table).matches()) {
            throw new IllegalArgumentException("Nome de tabela inválido em bankfake.chaos.deadlock.table: " + table);
        }
        this.jdbc = jdbc;
        this.tx = tx;
        this.table = table;
        this.deadlocks = Counter.builder("bankfake.chaos.deadlocks")
                .description("Deadlocks (SQLSTATE 40P01) provocados pelo chaos-agent").register(meters);
    }

    @Override
    public String kind() {
        return "deadlock";
    }

    @Override
    public synchronized void start(Map<String, String> params) {
        if (!threads.isEmpty()) {
            return;
        }
        for (String id : new String[] {ACCOUNT_A, ACCOUNT_B}) {
            jdbc.update("INSERT INTO " + table + " (id, owner_user_id, balance) VALUES (CAST(? AS uuid), 'chaos', 0) "
                    + "ON CONFLICT DO NOTHING", id);
        }
        spawn("chaos-deadlock-ab", ACCOUNT_A, ACCOUNT_B);
        spawn("chaos-deadlock-ba", ACCOUNT_B, ACCOUNT_A);
        log.warn("chaos_deadlock_started");
    }

    private void spawn(String name, String first, String second) {
        Thread t = new Thread(() -> loop(first, second), name);
        t.setDaemon(true);
        threads.add(t);
        t.start();
    }

    private void loop(String first, String second) {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                tx.executeWithoutResult(status -> {
                    lock(first);
                    pause();
                    lock(second);
                });
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                if (isDeadlock(e)) {
                    deadlocks.increment();
                    log.warn("chaos_deadlock_detected sqlstate={}", DEADLOCK_SQLSTATE);
                } else {
                    log.warn("chaos_deadlock_iteration_failed message={}", e.getMessage());
                    pause();
                }
            }
        }
    }

    private void lock(String id) {
        jdbc.queryForList("SELECT id FROM " + table + " WHERE id = CAST(? AS uuid) FOR UPDATE", id);
    }

    private static void pause() {
        try {
            Thread.sleep(LOCK_GAP_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrompido", e);
        }
    }

    private static boolean isDeadlock(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && DEADLOCK_SQLSTATE.equals(sql.getSQLState())) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    @Override
    public void stop() {
        List<Thread> toStop;
        synchronized (this) {
            toStop = new ArrayList<>(threads);
            threads.clear();
        }
        toStop.forEach(Thread::interrupt);
        for (Thread t : toStop) {
            try {
                t.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (!toStop.isEmpty()) {
            log.warn("chaos_deadlock_stopped");
        }
    }

    @Override
    public synchronized boolean active() {
        return !threads.isEmpty();
    }
}
