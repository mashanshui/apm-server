package com.shanshui.apmserver.platform.api;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 分析查询独立预算，不改变已有写入及其他业务 HTTP 调用。 */
class ClickHouseHttpClientQueryBudgetTests {

    /** 捕获真实 HTTP 报文并验证累计上传限制。 */
    @Test
    void sendsBoundedTables() throws Exception {
        // 记录请求行、媒体类型和正文。
        var captured = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            captured.set(exchange.getRequestURI() + " " + exchange.getRequestHeaders().getFirst("Content-Type")
                    + " " + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            // 一条外部记录。
            var table = new ClickHouseHttpClient.ExternalTable("_keys", "k String", "TabSeparated", new byte[]{65});
            var budget = new QueryBudget(1000, 7, 1024, 2048, 8);
            client(server).executeQuery("SELECT k", budget, java.util.List.of(table));
            for (String part : java.util.List.of("multipart/form-data; boundary=", "_keys_structure=k+String",
                    "_keys_format=TabSeparated", "name=\"query\"\r\n\r\nSELECT k", "name=\"_keys\"; filename=", "\r\n\r\nA\r\n--")) {
                assertTrue(captured.get().contains(part), part);
            }
            // 单表恰达上限，加上第一张表后超限。
            var large = new ClickHouseHttpClient.ExternalTable("more", "k String", "TabSeparated", new byte[4194304]);
            assertEquals(422, assertThrows(QueryValidationException.class,
                    () -> client(server).executeQuery("SELECT k", budget, java.util.List.of(table, large))).getStatus());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void propagatesLimitsAndRejectsOversizedResponse() throws Exception {
        AtomicReference<String> rawQuery = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            rawQuery.set(exchange.getRequestURI().getRawQuery());
            exchange.getRequestBody().readAllBytes();
            byte[] body = "123456789".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            ClickHouseHttpClient client = client(server);
            QueryBudget small = new QueryBudget(1000, 7, 1024, 2048, 8);
            assertEquals("QUERY_RESOURCE_LIMIT", assertThrows(QueryValidationException.class,
                    () -> client.executeQuery("SELECT 1", small)).getCode());
            assertTrue(rawQuery.get().contains("wait_end_of_query=1"));
            assertTrue(rawQuery.get().contains("max_rows_to_read=7"));
            assertTrue(rawQuery.get().contains("max_bytes_to_read=1024"));
            assertTrue(rawQuery.get().contains("max_memory_usage=2048"));
            assertTrue(rawQuery.get().contains("read_overflow_mode=throw"));
            assertEquals("123456789", client.execute("SELECT 1"));
        } finally {
            server.stop(0);
        }
    }

    /** 纯文本和外部表必须遵守相同的错误和取消语义。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void classifiesDatabaseBudgetErrorsWithoutReturningPartialRows(boolean external) throws Exception {
        // 按用例选择传输方式。
        java.util.List<ClickHouseHttpClient.ExternalTable> tables = external ? java.util.List.of(
                new ClickHouseHttpClient.ExternalTable("keys", "k String", "TabSeparated", new byte[]{65})) : java.util.List.of();
        AtomicReference<String> response = new AtomicReference<>("Code: 241. MEMORY_LIMIT_EXCEEDED");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = response.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            ClickHouseHttpClient client = client(server);
            QueryBudget budget = new QueryBudget(1000, 7, 1024, 2048, 8192);
            assertEquals("QUERY_RESOURCE_LIMIT", assertThrows(QueryValidationException.class,
                    () -> client.executeQuery("SELECT 1", budget, tables)).getCode());
            response.set("Code: 159. TIMEOUT_EXCEEDED");
            assertEquals("QUERY_TIMEOUT", assertThrows(QueryValidationException.class,
                    () -> client.executeQuery("SELECT 1", budget, tables)).getCode());
            response.set("Code: 60. UNKNOWN_TABLE");
            assertThrows(EventStoreUnavailableException.class, () -> client.executeQuery("SELECT 1", budget, tables));
        } finally {
            server.stop(0);
        }
    }

    /** 纯文本和外部表必须遵守相同的错误和取消语义。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void stopsWaitingWhenHttpBudgetExpiresOrCallerCancels(boolean external) throws Exception {
        // 按用例选择传输方式。
        java.util.List<ClickHouseHttpClient.ExternalTable> tables = external ? java.util.List.of(
                new ClickHouseHttpClient.ExternalTable("keys", "k String", "TabSeparated", new byte[]{65})) : java.util.List.of();
        CountDownLatch received = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            received.countDown();
            try {
                Thread.sleep(1500);
                exchange.sendResponseHeaders(200, -1);
            } catch (Exception ignored) {
                // 客户端超时或取消后关闭连接属于此测试的预期路径。
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            ClickHouseHttpClient client = client(server);
            QueryBudget shortBudget = new QueryBudget(50, 100, 1024, 2048, 8192);
            assertEquals("QUERY_TIMEOUT", assertThrows(QueryValidationException.class,
                    () -> client.executeQuery("SELECT 1", shortBudget, tables)).getCode());
            AtomicReference<String> cancelled = new AtomicReference<>();
            Thread worker = Thread.startVirtualThread(() -> {
                try {
                    client.executeQuery("SELECT 1", new QueryBudget(5000, 100, 1024, 2048, 8192), tables);
                } catch (QueryValidationException ex) {
                    cancelled.set(ex.getCode());
                }
            });
            assertTrue(received.await(2, TimeUnit.SECONDS));
            worker.interrupt();
            worker.join(2000);
            assertTrue(!worker.isAlive());
            assertEquals("QUERY_TIMEOUT", cancelled.get());
        } finally {
            server.stop(0);
        }
    }

    /** 即使响应头已发送，迟缓的成功与错误正文仍受同一截止时间限制。 */
    @Test void boundsSlowBodiesAfterHeaders() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(exchange.getRequestURI().getPath().equals("/error") ? 500 : 200, 0);
            exchange.getResponseBody().write('x');
            exchange.getResponseBody().flush();
            try { Thread.sleep(2000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            exchange.close();
        });
        server.start();
        try {
            for (String path : java.util.List.of("", "/error")) {
                ClickHouseProperties properties = new ClickHouseProperties();
                properties.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + path);
                long started = System.nanoTime();
                assertEquals("QUERY_TIMEOUT", assertThrows(QueryValidationException.class,
                        () -> new ClickHouseHttpClient(properties).executeQuery("SELECT 1",
                                new QueryBudget(50, 100, 1024, 2048, 8192))).getCode());
                assertTrue(java.time.Duration.ofNanos(System.nanoTime()-started).toMillis() < 1500);
            }
        } finally { server.stop(0); }
    }

    /** 测试服务不接触生产账号和查询数据。 */
    private ClickHouseHttpClient client(HttpServer server) {
        ClickHouseProperties properties = new ClickHouseProperties();
        properties.setUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setDatabase("apm");
        properties.setUsername("");
        return new ClickHouseHttpClient(properties);
    }
}
