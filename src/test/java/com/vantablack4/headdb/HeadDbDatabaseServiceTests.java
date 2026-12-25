package com.vantablack4.headdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

final class HeadDbDatabaseServiceTests {
    @Test
    void logsWhyTheRefreshAtStartFailed(@TempDir Path cache) throws Exception {
        CompletableFuture<Object> warned = new CompletableFuture<>();
        Logger logger = (Logger) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Logger.class}, (proxy, method, args) -> {
            if (method.getName().equals("warn")) {
                warned.complete(args[1]);
            }
            return null;
        });
        HeadDbConfig config = new HeadDbConfig(URI.create("http://127.0.0.1:1/manifest.json"), "primary", cache, false, true, 10);

        try (HeadDbDatabaseService service = HeadDbDatabaseService.create(config, logger)) {
            service.start();
            assertThat(warned.get(20, TimeUnit.SECONDS)).isInstanceOf(HeadDbOperationException.class);
        }
    }
}
