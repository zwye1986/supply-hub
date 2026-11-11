package com.aifuli.module.infra.framework.file.core.client.s3;

import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.*;

/** 原生OSS分派与既有S3签名契约回归，不访问真实云存储。 */
class S3NativeOssRoutingTest {

    @Test
    void aliyunUsesNativeOssSignatureAndPublicHost() {
        S3FileClient client = client(config("oss-cn-shanghai-internal.aliyuncs.com"));
        String url = client.presignPutUrl("20261026/证书.png");
        assertTrue(url.contains("OSSAccessKeyId="), url);
        assertFalse(url.contains("X-Amz-"), url);
        assertEquals("test-bucket.oss-cn-shanghai.aliyuncs.com", URI.create(url).getHost());
    }

    @Test
    void internalEndpointWithoutDomainDerivesPublicUrl() {
        S3FileClientConfig config = config("https://oss-cn-shanghai-internal.aliyuncs.com");
        config.setDomain(null);
        S3FileClient client = client(config);
        assertEquals("https://test-bucket.oss-cn-shanghai.aliyuncs.com/20261026/证书.png",
                client.presignGetUrl("20261026/证书.png", null));
    }

    @Test
    void privateGetUsesNativeSignatureAndPublicHost() {
        S3FileClientConfig config = config("oss-cn-shanghai.aliyuncs.com");
        config.setEnablePublicAccess(false);
        String url = client(config).presignGetUrl("20261026/证书.png", 60);
        assertTrue(url.contains("OSSAccessKeyId="), url);
        assertEquals("test-bucket.oss-cn-shanghai.aliyuncs.com", URI.create(url).getHost());
    }

    @Test
    void minioKeepsAwsS3Signature() {
        S3FileClientConfig config = config("http://127.0.0.1:9000");
        config.setDomain("http://127.0.0.1:9000/test-bucket");
        config.setEnablePathStyleAccess(true);
        String url = client(config).presignPutUrl("file.png");
        assertTrue(url.contains("X-Amz-Algorithm="), url);
        assertEquals("/test-bucket/file.png", URI.create(url).getPath());
    }

    private S3FileClient client(S3FileClientConfig config) {
        S3FileClient client = new S3FileClient(36L, config);
        client.init();
        return client;
    }

    private S3FileClientConfig config(String endpoint) {
        S3FileClientConfig config = new S3FileClientConfig();
        config.setEndpoint(endpoint);
        config.setDomain("https://test-bucket.oss-cn-shanghai.aliyuncs.com");
        config.setBucket("test-bucket");
        config.setAccessKey("test-access-key");
        config.setAccessSecret("test-secret-key");
        config.setEnablePathStyleAccess(false);
        config.setEnablePublicAccess(true);
        config.setRegion("cn-shanghai");
        return config;
    }
}
