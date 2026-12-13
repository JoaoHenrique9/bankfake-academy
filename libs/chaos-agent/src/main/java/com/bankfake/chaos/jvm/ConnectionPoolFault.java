package com.bankfake.chaos.jvm;

import com.bankfake.chaos.JvmFault;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Esgotamento do pool Hikari: abre {@code connections} transações, cada uma presa em
 * {@code SELECT pg_sleep(holdSeconds)}. O {@code stop} cancela as consultas ({@link Statement#cancel()}).
 */
public class ConnectionPoolFault implements JvmFault {

    private static final Logger log = LoggerFactory.getLogger(ConnectionPoolFault.class);

    private static final long STOP_DEADLINE_MS = 5000;
    private static final long CANCEL_RETRY_MS = 100;

    private final DataSource dataSource;
    private final List<Holder> holders = new ArrayList<>();

    public ConnectionPoolFault(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public String kind() {
        return "connection-pool";
    }

    @Override
    public synchronized void start(Map<String, String> params) {
        if (!holders.isEmpty()) {
            return;
        }
        int connections = (int) Math.max(1, Params.number(params, "connections", 10));
        long holdSeconds = Math.max(1, Params.number(params, "holdSeconds", 120));
        for (int i = 0; i < connections; i++) {
            Holder holder = new Holder(holdSeconds);
            Thread t = new Thread(holder, "chaos-pool-" + i);
            t.setDaemon(true);
            holder.thread = t;
            holders.add(holder);
            t.start();
        }
        log.warn("chaos_connection_pool_started connections={} holdSeconds={}", connections, holdSeconds);
    }

    @Override
    public void stop() {
        List<Holder> toStop;
        synchronized (this) {
            toStop = new ArrayList<>(holders);
            holders.clear();
        }
        // Statement.cancel() é no-op se chegar antes do execute: reenvia até cada thread terminar ou o prazo vencer.
        long deadline = System.nanoTime() + STOP_DEADLINE_MS * 1_000_000L;
        try {
            while (System.nanoTime() < deadline) {
                boolean anyAlive = false;
                for (Holder h : toStop) {
                    if (h.thread.isAlive()) {
                        anyAlive = true;
                        h.cancel();
                    }
                }
                if (!anyAlive) {
                    break;
                }
                Thread.sleep(CANCEL_RETRY_MS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        if (toStop.stream().anyMatch(h -> h.thread.isAlive())) {
            log.warn("chaos_connection_pool_stop_timeout");
        }
        if (!toStop.isEmpty()) {
            log.warn("chaos_connection_pool_stopped");
        }
    }

    @Override
    public synchronized boolean active() {
        return !holders.isEmpty();
    }

    private final class Holder implements Runnable {

        private final long holdSeconds;
        private volatile boolean cancelled;
        private volatile Statement statement;
        private volatile Thread thread;

        Holder(long holdSeconds) {
            this.holdSeconds = holdSeconds;
        }

        @Override
        public void run() {
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try (Statement st = connection.createStatement()) {
                    statement = st;
                    if (cancelled) {
                        return; // stop chegou enquanto esperava uma conexão do pool
                    }
                    st.execute("SELECT pg_sleep(" + holdSeconds + ")");
                } finally {
                    statement = null;
                    connection.rollback();
                }
            } catch (SQLException e) {
                if (!cancelled) {
                    log.warn("chaos_connection_pool_holder_failed message={}", e.getMessage());
                }
            }
        }

        void cancel() {
            cancelled = true;
            Statement st = statement;
            if (st != null) {
                try {
                    st.cancel();
                } catch (SQLException e) {
                    log.warn("chaos_connection_pool_cancel_failed message={}", e.getMessage());
                }
            }
            Thread t = thread;
            if (t != null) {
                t.interrupt();
            }
        }
    }
}
