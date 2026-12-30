package com.tinyceo.platform;

import io.vertx.core.Vertx;
import org.junit.jupiter.api.Test;

import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class PlatformRouterTest {
    @Test
    void registerGuardBeforeBoundedBodyRoutes() {
        var vertx = Vertx.vertx();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var db = new Database("jdbc:mysql://localhost:3306/tinyceo", "test", "test");
            var platform = new PlatformMain(vertx, db, false, "http://localhost:8080", executor);
            assertDoesNotThrow(platform::router);
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().join();
        }
    }
}
