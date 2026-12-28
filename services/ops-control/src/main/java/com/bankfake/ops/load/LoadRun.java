package com.bankfake.ops.load;

import com.bankfake.ops.load.LoadStatus.State;
import com.bankfake.ops.load.LoadStatus.Tick;
import com.bankfake.ops.load.LoadStatus.Totals;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Uma execução da carga. Uma thread dita o ritmo (quantas requisições devem sair agora, sem esperar as respostas) e
 * outra publica um ponto por segundo; separadas para um cliente SSE lento não atrasar a carga. Cada requisição ocupa
 * um usuário; sem usuário livre ela é descartada, então um serviço travado não acumula requisições em memória.
 */
final class LoadRun {

    private static final Logger log = LoggerFactory.getLogger(LoadRun.class);
    private static final long PACE_MS = 20;
    private static final int WINDOW_SECONDS = 5;
    static final int MAX_SERIES = 300;

    private final String id = UUID.randomUUID().toString();
    private final LoadConfig config;
    private final GatewayClient gateway;
    private final Queue<Integer> freeUsers = new ConcurrentLinkedQueue<>();
    private final CountDownLatch stopRequested = new CountDownLatch(1);
    private final CountDownLatch ended = new CountDownLatch(1);

    // Tudo abaixo é protegido por "this".
    private State state = State.STARTING;
    private Instant startedAt = Instant.now();
    private long startedNanos;
    private long sent;
    private long dropped;
    private int inFlight;
    private long secondResponses;
    private long secondErrors;
    private final Map<String, Long> byStatus = new TreeMap<>();
    private final LatencyHistogram total = new LatencyHistogram();
    private final Deque<LatencyHistogram> window = new ArrayDeque<>();
    private final Deque<Tick> series = new ArrayDeque<>();

    LoadRun(LoadConfig config, GatewayClient gateway) {
        this.config = config;
        this.gateway = gateway;
        for (int user = 0; user < config.users(); user++) {
            freeUsers.add(user);
        }
        window.add(new LatencyHistogram());
    }

    void requestStop() {
        stopRequested.countDown();
    }

    boolean stopRequested() {
        return stopRequested.getCount() == 0;
    }

    synchronized State state() {
        return state;
    }

    synchronized Instant endsAt() {
        return startedAt.plusSeconds(config.durationSeconds());
    }

    synchronized void markStarted() {
        startedAt = Instant.now();
    }

    /** Encerra uma carga que foi parada antes de sair a primeira requisição. */
    synchronized void abandon() {
        state = State.STOPPED;
    }

    /**
     * Roda em segundo plano até o fim da duração ou {@link #requestStop()}.
     *
     * @param accounts contas com saldo (duas ou mais)
     * @param emptyAccount conta sem saldo, para o 422
     * @param onEnd limpeza, antes de o estado final aparecer
     */
    void launch(List<String> accounts, String emptyAccount, Runnable onEnd, Consumer<LoadStatus> onTick) {
        synchronized (this) {
            state = State.RUNNING;
            startedNanos = System.nanoTime();
        }
        Thread.ofVirtual().name("load-pacer").start(() -> {
            try {
                pace(accounts, emptyAccount);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                log.error("Carga {} interrompida por erro", id, e);
                requestStop();
            } finally {
                try {
                    onEnd.run();
                } finally {
                    synchronized (this) {
                        state = stopRequested() ? State.STOPPED : State.FINISHED;
                    }
                    ended.countDown();
                }
            }
        });
        Thread.ofVirtual().name("load-reporter").start(() -> report(onTick));
    }

    private void pace(List<String> accounts, String emptyAccount) throws InterruptedException {
        ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor();
        try {
            double due = 0;
            double last = 0;
            while (true) {
                double now = elapsedSeconds();
                if (now >= config.durationSeconds()) {
                    break;
                }
                // Depois de uma pausa longa (GC, máquina suspensa) não despeja o atraso todo de uma vez.
                due += config.pattern().targetRps(config, now) * Math.min(now - last, 1);
                last = now;
                for (; due >= 1; due--) {
                    dispatch(requests, accounts, emptyAccount);
                }
                if (stopRequested.await(PACE_MS, TimeUnit.MILLISECONDS)) {
                    return;
                }
            }
            // Fim normal: espera as respostas que faltam, a menos que alguém mande parar.
            requests.shutdown();
            long deadline = System.nanoTime() + Duration.ofMillis(LatencyHistogram.MAX_MS + 1000L).toNanos();
            while (!requests.isTerminated() && System.nanoTime() < deadline) {
                if (stopRequested.await(PACE_MS, TimeUnit.MILLISECONDS)) {
                    return;
                }
            }
        } finally {
            requests.shutdownNow();
        }
    }

    private void dispatch(ExecutorService requests, List<String> accounts, String emptyAccount) {
        Integer user = freeUsers.poll();
        synchronized (this) {
            if (user == null) {
                dropped++;
                return;
            }
            sent++;
            inFlight++;
        }
        requests.execute(() -> {
            String outcome = null;
            long start = System.nanoTime();
            try {
                outcome = gateway.send(call(user, accounts, emptyAccount));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); // parada pedida: esta requisição não entra na conta
            } finally {
                complete(outcome, (System.nanoTime() - start) / 1_000_000);
                freeUsers.add(user);
            }
        });
    }

    private GatewayClient.Call call(int user, List<String> accounts, String emptyAccount) {
        var random = ThreadLocalRandom.current();
        LoadOperation operation = config.mix().pick(random.nextInt(config.mix().total()));
        String account = accounts.get(user % accounts.size());
        String target = accounts.get((user + 1) % accounts.size());
        if (random.nextInt(100) < config.businessErrorPercent()) {
            switch (operation) {
                case BALANCE -> account = UUID.randomUUID().toString();
                case TRANSFER, INTERBANK -> account = emptyAccount;
                default -> { } // extrato e notificações de conta inexistente respondem 200 com lista vazia
            }
        }
        return new GatewayClient.Call(operation, "load-user-" + (user + 1), account, target);
    }

    private synchronized void complete(String outcome, long millis) {
        inFlight--;
        if (outcome == null) {
            sent--;
            return;
        }
        byStatus.merge(outcome, 1L, Long::sum);
        total.record(millis);
        window.getLast().record(millis);
        secondResponses++;
        if (outcome.startsWith("5") || !Character.isDigit(outcome.charAt(0))) {
            secondErrors++;
        }
    }

    private void report(Consumer<LoadStatus> onTick) {
        try {
            double last = 0;
            boolean over = false;
            while (!over) {
                over = ended.await(1, TimeUnit.SECONDS);
                double now = elapsedSeconds();
                tick(now, Math.max(now - last, 0.001));
                last = now;
                onTick.accept(status(1));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.error("Resultados da carga {} pararam de ser publicados", id, e);
        }
    }

    private synchronized void tick(double now, double interval) {
        int second = (int) Math.round(now);
        if (!series.isEmpty() && series.getLast().second() >= second) {
            return; // último ponto, logo depois do anterior: o total já traz tudo
        }
        LatencyHistogram recent = new LatencyHistogram();
        window.forEach(recent::add);
        double target = now < config.durationSeconds() && state.live() ? config.pattern().targetRps(config, now) : 0;
        series.addLast(new Tick(second, target, secondResponses / interval,
                secondErrors / interval, inFlight, recent.percentile(0.50), recent.percentile(0.95),
                recent.percentile(0.99)));
        if (series.size() > MAX_SERIES) {
            series.removeFirst();
        }
        secondResponses = 0;
        secondErrors = 0;
        window.addLast(new LatencyHistogram());
        if (window.size() > WINDOW_SECONDS) {
            window.removeFirst();
        }
    }

    private synchronized double elapsedSeconds() {
        return (System.nanoTime() - startedNanos) / 1e9;
    }

    LoadStatus status() {
        return status(MAX_SERIES);
    }

    private synchronized LoadStatus status(int points) {
        List<Tick> all = new ArrayList<>(series);
        Totals totals = new Totals(sent, dropped, new TreeMap<>(byStatus), total.percentile(0.50),
                total.percentile(0.95), total.percentile(0.99));
        return new LoadStatus(id, state, config, startedAt, startedAt.plusSeconds(config.durationSeconds()), totals,
                List.copyOf(all.subList(Math.max(0, all.size() - points), all.size())));
    }
}
