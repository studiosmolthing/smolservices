package com.tinyceo.worker;

import com.tinyceo.contracts.Empty;
import com.tinyceo.contracts.RoutingRpcGrpc;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class WorkerMain {
    private static final Metadata.Key<String> WORKER = Metadata.Key.of("x-tiny-worker", Metadata.ASCII_STRING_MARSHALLER);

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
        Thread main = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            stopping.set(true);
            channel.shutdownNow();
            main.interrupt();
        }));

        System.out.println("Routing worker started (durable database polling; CDC delivery is a later phase)");
        int failures = 0;
        try {
            while (!stopping.get()) {
                try {
                    int routed = stub.withDeadlineAfter(10, TimeUnit.SECONDS)
                        .drainPending(Empty.getDefaultInstance()).getRouted();
                    if (routed > 0) System.out.println("Routing batch completed: " + routed + " offer(s)");
                    if (failures > 0) System.out.println("Routing worker recovered");
                    failures = 0;
                } catch (StatusRuntimeException unavailable) {
                    if (stopping.get()) break;
                    if (failures == 0 || failures % 10 == 0) {
                        System.err.println("Routing RPC failed: " + unavailable.getStatus().getCode());
                    }
                    failures = Math.min(failures + 1, 100);
                }
                // Serialized requests, no overlapping jobs; retry transient errors with capped backoff.
                Thread.sleep(failures == 0 ? interval
                    : Math.min(Math.max(interval, 30_000), interval * (1L << Math.min(failures, 5))));
            }
        } catch (InterruptedException interrupted) {
            if (!stopping.get()) throw interrupted;
            Thread.currentThread().interrupt();
        } finally {
            channel.shutdownNow();
        }
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
