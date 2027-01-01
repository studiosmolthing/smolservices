package com.tinyceo.worker;

import com.tinyceo.contracts.AcknowledgeOutboxRequest;
import com.tinyceo.contracts.Empty;
import com.tinyceo.telemetry.Metrics;
import com.tinyceo.contracts.RoutingRpcGrpc;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class WorkerMain {
    private static final Metadata.Key<String> WORKER = Metadata.Key.of("x-tiny-worker", Metadata.ASCII_STRING_MARSHALLER);
    static final String DEFAULT_GROUP = "tinyceo-routing-v1";

    private WorkerMain() {}

    public static void main(String[] args) throws InterruptedException {
        String token = System.getenv("WORKER_TOKEN");
        if (token == null || token.length() < 20) throw new IllegalStateException("WORKER_TOKEN must be a private random value.");
        long interval = Long.parseLong(env("POLL_INTERVAL_MS", "1000"));
        if (interval < 250 || interval > 60_000) throw new IllegalArgumentException("Invalid poll interval.");

        var channel = ManagedChannelBuilder
            .forAddress(env("GRPC_HOST", "platform-service"), Integer.parseInt(env("GRPC_PORT", "9090")))
            .usePlaintext() // Only on the private demo network.
            .build();
        var metadata = new Metadata();
        metadata.put(WORKER, token);
        var stub = RoutingRpcGrpc.newBlockingStub(channel)
            .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata));
        var stopping = new AtomicBoolean(false);
        var drain = new DrainRunner(stub, interval);
        var bootstrap = System.getenv("KAFKA_BOOTSTRAP_SERVERS");
        var cdc = bootstrap == null || bootstrap.isBlank() ? null :
            new KafkaOutboxConsumer(bootstrap, env("KAFKA_CONSUMER_GROUP", DEFAULT_GROUP), drain::run,
                events -> stub.withDeadlineAfter(10, TimeUnit.SECONDS).acknowledgeOutbox(
                    AcknowledgeOutboxRequest.newBuilder().addAllEvents(events).build()), stopping);
        var recovery = Executors.newSingleThreadScheduledExecutor();
        recovery.scheduleWithFixedDelay(drain::recover, 0, interval, TimeUnit.MILLISECONDS);

        Thread main = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            stopping.set(true);
            if (cdc != null) cdc.wakeup();
            recovery.shutdownNow();
            channel.shutdownNow();
            main.interrupt();
        }));

        Metrics.startIfEnabled();
        try {
            if (cdc == null) {
                System.out.println("Routing worker started (durable database polling)");
                while (!stopping.get()) Thread.sleep(interval);
            } else {
                System.out.println("Routing worker started (Kafka CDC + durable recovery)");
                cdc.run();
            }
        } catch (InterruptedException interrupted) {
            if (!stopping.get()) throw interrupted;
            Thread.currentThread().interrupt();
        } finally {
            stopping.set(true);
            recovery.shutdownNow();
            channel.shutdownNow();
        }
    }

    /** Serializes periodic recovery and event-driven drains against the same backend. */
    private static final class DrainRunner {
        private final RoutingRpcGrpc.RoutingRpcBlockingStub stub;
        private final long interval;
        private int failures;
        private long nextRecovery;

        DrainRunner(RoutingRpcGrpc.RoutingRpcBlockingStub stub, long interval) {
            this.stub = stub;
            this.interval = interval;
        }

        synchronized void run() {
            int routed;
            try {
                routed = stub.withDeadlineAfter(10, TimeUnit.SECONDS).drainPending(Empty.getDefaultInstance()).getRouted();
            } catch(RuntimeException failure) {
                Metrics.INSTANCE.increment(Metrics.Counter.ROUTING_DRAINS_FAILURE);
                throw failure;
            }
            Metrics.INSTANCE.increment(Metrics.Counter.ROUTING_DRAINS_SUCCESS);
            Metrics.INSTANCE.add(Metrics.Counter.ROUTING_OFFERS,routed);
            if (routed > 0) System.out.println("Routing batch completed: " + routed + " offer(s)");
            if (failures > 0) System.out.println("Routing worker recovered");
            failures = 0;
            nextRecovery = 0;
        }

        synchronized void recover() {
            if (nextRecovery != 0 && System.nanoTime() < nextRecovery) return;
            try { run(); }
            catch (RuntimeException failure) {
                if (failures == 0 || failures % 10 == 0) {
                    String code = failure instanceof StatusRuntimeException status
                        ? status.getStatus().getCode().toString() : failure.getClass().getSimpleName();
                    System.err.println("Durable routing recovery failed: " + code);
                }
                failures = Math.min(failures + 1, 100);
                long delay = Math.min(Math.max(interval, 30_000), interval * (1L << Math.min(failures, 5)));
                nextRecovery = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delay);
            }
        }
    }

    static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
