package com.aifuli.module.infra.framework.file.core.client.oss;

import com.aifuli.framework.common.util.http.HttpUtils;
import com.aifuli.module.infra.framework.file.core.client.FileClient;
import com.aifuli.module.infra.framework.file.core.client.s3.S3FileClientConfig;
import com.aliyun.oss.ClientBuilderConfiguration;
import com.aliyun.oss.HttpMethod;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import com.aliyun.oss.model.GenericRequest;
import com.aliyun.oss.model.GetObjectRequest;
import com.aliyun.oss.model.OSSObject;
import com.aliyun.oss.model.ObjectMetadata;
import com.aliyun.oss.model.PutObjectRequest;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 阿里云原生OSS适配器。服务端使用配置endpoint，浏览器URL及签名单独使用公网domain。
 * 每次操作持有并关闭自己的SDK客户端，配置刷新不关闭其它请求正在使用的连接。
 * 兼容既有S3配置ID和历史对象key，不参与文件记录持久化。
 * 设计：docs/superpowers/specs/2026-10-26-aliyun-oss-native-upload-design.md#3-内外网地址与资源管理。
 */
@Slf4j
public class AliyunOssFileClient implements FileClient {

    private static final Duration DEFAULT_EXPIRATION = Duration.ofHours(24);
    private static final Pattern OSS_HOST = Pattern.compile("oss-[a-z0-9-]+\\.aliyuncs\\.com");
    private static final String INTERNAL_SUFFIX = "-internal.aliyuncs.com";
    private static final String PUBLIC_SUFFIX = ".aliyuncs.com";
    private static final int SINGLE_ATTEMPT = 1;

    private final Long id;
    private final String endpoint;
    private final String domain;
    private final String bucket;
    private final String accessKey;
    private final String accessSecret;
    private final boolean publicAccess;
    private final boolean pathStyle;

    public AliyunOssFileClient(Long id, S3FileClientConfig config) {
        this.id = id;
        this.endpoint = withProtocol(config.getEndpoint());
        this.bucket = config.getBucket();
        this.accessKey = config.getAccessKey();
        this.accessSecret = config.getAccessSecret();
        this.publicAccess = !Boolean.FALSE.equals(config.getEnablePublicAccess());
        this.pathStyle = Boolean.TRUE.equals(config.getEnablePathStyleAccess());
        this.domain = resolveDomain(config.getDomain());
    }

    /**
     * 仅标准OSS节点选择原生SDK；域名后缀相似、携带凭证或路径的地址不误分派。
     * 设计：docs/superpowers/specs/2026-10-26-aliyun-oss-native-upload-design.md#2-客户端分派与兼容契约。
     */
    public static boolean supportsEndpoint(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(withProtocol(endpoint));
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null
                    && OSS_HOST.matcher(uri.getHost().toLowerCase(Locale.ROOT)).matches()
                    && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                    && (uri.getPath().isEmpty() || "/".equals(uri.getPath()));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    @Override
    public Long getId() {
        return id;
    }

    @Override
    public String upload(byte[] content, String path, String type) {
        execute(Action.PUT_OBJECT, client -> {
            ObjectMetadata metadata = new ObjectMetadata();
            metadata.setContentLength(content.length);
            metadata.setContentType(type);
            PutObjectRequest request = new PutObjectRequest(bucket, path,
                    new ByteArrayInputStream(content), metadata);
            request.setLogEnabled(false);
            client.putObject(request);
            return null;
        });
        return presignGetUrl(path, null);
    }

    @Override
    public void delete(String path) {
        execute(Action.DELETE_OBJECT, client -> {
            GenericRequest request = new GenericRequest(bucket, path);
            request.setLogEnabled(false);
            client.deleteObject(request);
            return null;
        });
    }

    @Override
    public byte[] getContent(String path) {
        return execute(Action.GET_OBJECT, client -> {
            GetObjectRequest request = new GetObjectRequest(bucket, path);
            request.setLogEnabled(false);
            try (OSSObject object = client.getObject(request)) {
                return object.getObjectContent().readAllBytes();
            }
        });
    }

    @Override
    public String presignPutUrl(String path) {
        return presign(path, HttpMethod.PUT, DEFAULT_EXPIRATION);
    }

    @Override
    public String presignGetUrl(String url, Integer expirationSeconds) {
        String path = url;
        if (url.startsWith(domain + "/")) {
            path = url.substring(domain.length() + 1);
            int queryIndex = path.indexOf('?');
            if (queryIndex >= 0) {
                path = path.substring(0, queryIndex);
            }
            path = HttpUtils.decodeUrlPath(path);
        }
        if (publicAccess) {
            return domain + "/" + path;
        }
        Duration expiration = expirationSeconds == null ? DEFAULT_EXPIRATION : Duration.ofSeconds(expirationSeconds);
        return presign(path, HttpMethod.GET, expiration);
    }

    /** 签名仅在本地计算，以公网地址作为签名节点，不能把内网地址返回给浏览器。 */
    private String presign(String path, HttpMethod method, Duration expiration) {
        URI uri = URI.create(domain);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        String bucketPrefix = bucket + ".oss-";
        boolean bucketHost = host.startsWith(bucketPrefix) && host.endsWith(PUBLIC_SUFFIX);
        String signingEndpoint = bucketHost ? domain.replace("://" + bucket + ".", "://") : domain;
        OSS client = createClient(signingEndpoint, !bucketHost, false);
        try {
            GeneratePresignedUrlRequest request = new GeneratePresignedUrlRequest(bucket, path, method);
            request.setExpiration(Date.from(Instant.now().plus(expiration)));
            return client.generatePresignedUrl(request).toString();
        } finally {
            client.shutdown();
        }
    }

    /**
     * 一个适配器操作对应一个实际网络尝试。关闭SDK隐式重试和异常报文日志，避免未知写入结果
     * 被透明重发；失败保留原异常上抛，HTTP终结边界负责堆栈。下载耗时包含响应流读取。
     * 设计：docs/superpowers/specs/2026-10-26-aliyun-oss-native-upload-design.md#3-内外网地址与资源管理；
     * 日志责任：docs/superpowers/specs/2026-10-04-logging-standardization-spec.md#25-外部与第三方系统httpfeignsdk调用日志规范。
     */
    private <T> T execute(Action action, OssOperation<T> operation) {
        OSS client = createClient(endpoint, false, pathStyle);
        String callId = UUID.randomUUID().toString().replace("-", "");
        long start = System.nanoTime();
        log.info("[ossRequest][OSS调用开始] remoteSystem=ALIYUN_OSS, remoteAction={}, callId={}, attempt={}",
                action, callId, SINGLE_ATTEMPT);
        try {
            T result = operation.apply(client);
            log.info("[ossResponse][OSS调用完成] remoteSystem=ALIYUN_OSS, remoteAction={}, callId={}, attempt={}, elapsedMs={}",
                    action, callId, SINGLE_ATTEMPT, elapsedMs(start));
            return result;
        } catch (OSSException ex) {
            log.warn("[ossResponse][OSS返回失败] remoteSystem=ALIYUN_OSS, remoteAction={}, callId={}, attempt={}, remoteCode={}, elapsedMs={}",
                    action, callId, SINGLE_ATTEMPT, ex.getErrorCode(), elapsedMs(start));
            throw ex;
        } catch (RuntimeException | IOException ex) {
            log.warn("[ossFailure][OSS调用未完成] remoteSystem=ALIYUN_OSS, remoteAction={}, callId={}, attempt={}, failureStage=TRANSPORT_OR_READ, errorCode={}, elapsedMs={}",
                    action, callId, SINGLE_ATTEMPT, ex.getClass().getSimpleName(), elapsedMs(start));
            if (ex instanceof IOException ioException) {
                throw new UncheckedIOException(ioException);
            }
            throw (RuntimeException) ex;
        } finally {
            client.shutdown();
        }
    }

    private OSS createClient(String clientEndpoint, boolean cname, boolean usePathStyle) {
        ClientBuilderConfiguration configuration = new ClientBuilderConfiguration();
        configuration.setSupportCname(cname);
        configuration.setSLDEnabled(usePathStyle);
        configuration.setMaxErrorRetry(0);
        return new OSSClientBuilder().build(clientEndpoint, accessKey, accessSecret, configuration);
    }

    private String resolveDomain(String configuredDomain) {
        String value = configuredDomain;
        if (value == null || value.isBlank()) {
            URI uri = URI.create(endpoint);
            String publicHost = uri.getHost().toLowerCase(Locale.ROOT).replace(INTERNAL_SUFFIX, PUBLIC_SUFFIX);
            value = "https://" + bucket + "." + publicHost;
        }
        value = value.replaceAll("/+$", "");
        URI uri = URI.create(value);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || !uri.getPath().isEmpty()
                || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost().toLowerCase(Locale.ROOT).endsWith(INTERNAL_SUFFIX)) {
            throw new IllegalArgumentException("OSS domain必须是公网HTTP(S)域名根地址");
        }
        return value;
    }

    private static String withProtocol(String value) {
        return value.contains("://") ? value : "https://" + value;
    }

    private static long elapsedMs(long start) {
        return Duration.ofNanos(System.nanoTime() - start).toMillis();
    }

    private enum Action {
        PUT_OBJECT, GET_OBJECT, DELETE_OBJECT
    }

    @FunctionalInterface
    private interface OssOperation<T> {
        T apply(OSS client) throws IOException;
    }
}
