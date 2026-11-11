package com.aifuli.module.infra.framework.file.core.client.oss;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import com.aifuli.module.infra.dal.dataobject.file.FileConfigDO;
import com.aifuli.module.infra.framework.file.core.client.s3.S3FileClientConfig;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.ClientException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** 使用本机HTTP服务接收真实原生SDK请求，不使用真实凭证或共享桶。 */
class AliyunOssFileClientTest {
    private HttpServer server;
    private final Logger logger = (Logger) LoggerFactory.getLogger(AliyunOssFileClient.class);
    private ListAppender<ILoggingEvent> logs;
    private Level previousLevel;
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private byte[] object;
    private volatile int errorStatus;

    @BeforeEach
    void startServer() throws IOException {
        previousLevel = logger.getLevel();
        logger.setLevel(Level.INFO);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        logger.detachAppender(logs);
        logger.setLevel(previousLevel);
        logs.stop();
    }

    @Test
    void nativeSdkUploadsOriginalBytesAndMimeThenReadsAndDeletes() {
        AliyunOssFileClient client = new AliyunOssFileClient(36L, localConfig());
        byte[] content = new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10, 0, 1, (byte) 255};
        String key = "20261026/证书 +原图.png";
        String url = client.upload(content, key, "image/png");
        assertEquals("https://test-bucket.oss-cn-shanghai.aliyuncs.com/" + key, url);
        assertArrayEquals(content, client.getContent(key));
        client.delete(key);
        assertEquals(List.of("PUT", "GET", "DELETE"), received.stream().map(Received::method).toList());
        Received put = received.getFirst();
        assertEquals("/test-bucket/" + key, put.path());
        assertArrayEquals(content, put.body());
        assertEquals("image/png", put.type());
        assertEquals(String.valueOf(content.length), put.length());
        assertTrue(put.authorization().startsWith("OSS test-access-key:"));
        assertNull(object);
    }

    @Test
    void uploadFailurePropagatesAndDoesNotRetryUnknownWrite() {
        errorStatus = 503;
        AliyunOssFileClient client = new AliyunOssFileClient(36L, localConfig());
        OSSException exception = assertThrows(OSSException.class,
                () -> client.upload(new byte[]{1, 2}, "rejected.png", "image/png"));
        assertEquals("ServiceUnavailable", exception.getErrorCode());
        assertEquals(1, received.size());
        assertEquals(2, logs.list.size());
        ILoggingEvent request = logs.list.getFirst();
        ILoggingEvent response = logs.list.getLast();
        assertTrue(request.getFormattedMessage().startsWith("[ossRequest]"));
        assertTrue(response.getFormattedMessage().startsWith("[ossResponse]"));
        assertEquals(Level.WARN, response.getLevel());
        assertEquals(request.getArgumentArray()[1], response.getArgumentArray()[1]);
        assertInstanceOf(Long.class, response.getArgumentArray()[response.getArgumentArray().length - 1]);
        for (ILoggingEvent event : logs.list) {
            assertNull(event.getThrowableProxy());
            assertFalse(event.getFormattedMessage().contains("test-access-key"));
            assertFalse(event.getFormattedMessage().contains("test-secret-key"));
        }
    }

    @Test
    void readAndDeleteDenialsPropagate() {
        errorStatus = 403;
        AliyunOssFileClient client = new AliyunOssFileClient(36L, localConfig());
        assertEquals("AccessDenied", assertThrows(OSSException.class,
                () -> client.getContent("denied.png")).getErrorCode());
        assertEquals("AccessDenied", assertThrows(OSSException.class,
                () -> client.delete("denied.png")).getErrorCode());
        assertEquals(2, received.size());
    }

    @Test
    void transportFailureHasOneTerminalSummaryAndKeepsCause() {
        AliyunOssFileClient client = new AliyunOssFileClient(36L, localConfig());
        server.stop(0);
        ClientException exception = assertThrows(ClientException.class, () -> client.getContent("missing.png"));
        assertNotNull(exception.getCause());
        assertEquals(2, logs.list.size());
        assertTrue(logs.list.getLast().getFormattedMessage().startsWith("[ossFailure]"));
        assertNull(logs.list.getLast().getThrowableProxy());
    }

    @Test
    void publicDomainSignsPutAndPrivateGetWithoutNetwork() {
        S3FileClientConfig config = localConfig();
        config.setEndpoint("oss-cn-shanghai-internal.aliyuncs.com");
        config.setEnablePublicAccess(false);
        config.setEnablePathStyleAccess(false);
        AliyunOssFileClient client = new AliyunOssFileClient(36L, config);
        String key = "20261026/证书 +.png";
        URI put = URI.create(client.presignPutUrl(key));
        URI get = URI.create(client.presignGetUrl(config.getDomain() + "/" + key + "?old=1", 60));
        assertEquals("test-bucket.oss-cn-shanghai.aliyuncs.com", put.getHost());
        assertEquals(put.getHost(), get.getHost());
        assertEquals("/" + key, put.getPath());
        assertEquals(put.getPath(), get.getPath());
        Map<String, String> putParams = query(put);
        Map<String, String> getParams = query(get);
        assertEquals("test-access-key", getParams.get("OSSAccessKeyId"));
        long now = Instant.now().getEpochSecond();
        assertTrue(Math.abs(Long.parseLong(getParams.get("Expires")) - now - 60) <= 2);
        assertTrue(Math.abs(Long.parseLong(putParams.get("Expires")) - now - 86400) <= 2);
        assertNotEquals(getParams.get("Signature"), putParams.get("Signature"));
        assertTrue(received.isEmpty());
    }

    @Test
    void cnameSigningDoesNotPrependBucketAndUsesNativeSignature() {
        S3FileClientConfig config = localConfig();
        config.setDomain("https://static.example.com/");
        config.setEnablePublicAccess(false);
        URI uri = URI.create(new AliyunOssFileClient(36L, config).presignGetUrl("folder/a.png", 300));
        assertEquals("static.example.com", uri.getHost());
        assertEquals("/folder/a.png", uri.getPath());
        assertTrue(query(uri).containsKey("OSSAccessKeyId"));
    }

    @Test
    void endpointRecognitionIsStrict() {
        for (String endpoint : List.of("oss-cn-shanghai.aliyuncs.com", "https://oss-cn-shanghai-internal.aliyuncs.com/", "http://oss-cn-beijing.aliyuncs.com")) {
            assertTrue(AliyunOssFileClient.supportsEndpoint(endpoint), endpoint);
        }
        List<String> rejected = new ArrayList<>(Arrays.asList(null, "", "oss-cn-shanghai.aliyuncs.com.evil.example",
                "https://oss-cn-shanghai.aliyuncs.com/folder", "https://user@oss-cn-shanghai.aliyuncs.com",
                "ftp://oss-cn-shanghai.aliyuncs.com", "oss-cn-shanghai.aliyuncs.com?x=1", "http://127.0.0.1:9000"));
        for (String endpoint : rejected) {
            assertFalse(AliyunOssFileClient.supportsEndpoint(endpoint), String.valueOf(endpoint));
        }
    }

    @Test
    void existingS3ConfigJsonRoundTripsWithoutMigration() {
        FileConfigDO.FileClientConfigTypeHandler handler = new FileConfigDO.FileClientConfigTypeHandler(S3FileClientConfig.class);
        S3FileClientConfig original = localConfig();
        Object restored = handler.parse(handler.toJson(original));
        assertInstanceOf(S3FileClientConfig.class, restored);
        assertEquals(original, restored);
        assertFalse(original.toString().contains("test-access-key"));
        assertFalse(original.toString().contains("test-secret-key"));
    }

    @Test
    void rejectsInternalOrPathBasedBrowserDomain() {
        for (String domain : List.of("https://test-bucket.oss-cn-shanghai-internal.aliyuncs.com", "https://static.example.com/prefix")) {
            S3FileClientConfig config = localConfig();
            config.setDomain(domain);
            assertThrows(IllegalArgumentException.class, () -> new AliyunOssFileClient(36L, config));
        }
    }

    private S3FileClientConfig localConfig() {
        S3FileClientConfig config = new S3FileClientConfig();
        config.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        config.setBucket("test-bucket");
        config.setAccessKey("test-access-key");
        config.setAccessSecret("test-secret-key");
        config.setDomain("https://test-bucket.oss-cn-shanghai.aliyuncs.com");
        config.setEnablePublicAccess(true);
        config.setEnablePathStyleAccess(true);
        return config;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            byte[] body = exchange.getRequestBody().readAllBytes();
            received.add(new Received(exchange.getRequestMethod(), exchange.getRequestURI().getPath(), body,
                    exchange.getRequestHeaders().getFirst("Content-Type"), exchange.getRequestHeaders().getFirst("Content-Length"),
                    exchange.getRequestHeaders().getFirst("Authorization")));
            exchange.getResponseHeaders().set("x-oss-request-id", "local-test");
            if (errorStatus > 0) {
                String code = errorStatus == 503 ? "ServiceUnavailable" : "AccessDenied";
                byte[] error = ("<Error><Code>" + code + "</Code><Message>local rejection</Message><RequestId>local-test</RequestId><HostId>local</HostId></Error>").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(errorStatus, error.length);
                exchange.getResponseBody().write(error);
                return;
            }
            switch (exchange.getRequestMethod()) {
                case "PUT" -> {
                    object = body;
                    exchange.getResponseHeaders().set("ETag", "\"local-etag\"");
                    exchange.sendResponseHeaders(200, -1);
                }
                case "GET" -> {
                    exchange.sendResponseHeaders(200, object.length);
                    exchange.getResponseBody().write(object);
                }
                case "DELETE" -> {
                    object = null;
                    exchange.sendResponseHeaders(204, -1);
                }
                default -> exchange.sendResponseHeaders(405, -1);
            }
        }
    }

    private Map<String, String> query(URI uri) {
        return Arrays.stream(uri.getRawQuery().split("&")).map(part -> part.split("=", 2))
                .collect(Collectors.toMap(pair -> pair[0], pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8)));
    }

    private record Received(String method, String path, byte[] body, String type, String length, String authorization) {}
}
