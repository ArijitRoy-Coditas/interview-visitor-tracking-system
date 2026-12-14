package com.coditas.visitortracker.photo;

import static org.assertj.core.api.Assertions.assertThat;

import com.coditas.visitortracker.common.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.s3.S3Client;

/** app.storage.type picks the ObjectStore: local (default) or s3. */
class StorageSelectionTest {
    @Configuration
    @EnableConfigurationProperties(AppProperties.class)
    static class Props {}

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Props.class, LocalObjectStore.class, ObjectStoreConfig.class)
            .withPropertyValues("app.photo-dir=target/test-photos-selection", "app.encryption-key=x", "app.ack-token-secret=x");

    @Test
    void defaultIsTheLocalDiskStore() {
        runner.run(ctx -> {
            assertThat(ctx).hasSingleBean(ObjectStore.class);
            assertThat(ctx.getBean(ObjectStore.class)).isInstanceOf(LocalObjectStore.class);
            assertThat(ctx).doesNotHaveBean(S3Client.class);
        });
    }

    @Test
    void explicitLocalIsTheLocalDiskStore() {
        runner.withPropertyValues("app.storage.type=local").run(ctx -> assertThat(ctx.getBean(ObjectStore.class)).isInstanceOf(LocalObjectStore.class));
    }

    @Test
    void s3SelectsTheS3AdapterWithEndpointOverrideAndStaticKeys() {
        runner.withPropertyValues("app.storage.type=s3", "app.storage.s3.bucket=my-bucket", "app.storage.s3.region=ap-south-1",
                        "app.storage.s3.endpoint=http://localhost:19000", "app.storage.s3.path-style-access=true",
                        "app.storage.s3.access-key=minio", "app.storage.s3.secret-key=minio12345")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(ObjectStore.class);
                    assertThat(ctx.getBean(ObjectStore.class)).isInstanceOf(S3ObjectStore.class);
                    assertThat(ctx).hasSingleBean(S3Client.class);
                });
    }

    @Test
    void s3WithoutABucketRefusesToStart() {
        runner.withPropertyValues("app.storage.type=s3", "app.storage.s3.access-key=a", "app.storage.s3.secret-key=b").run(ctx -> {
            assertThat(ctx).hasFailed();
            assertThat(ctx.getStartupFailure()).hasRootCauseMessage("app.storage.s3.bucket is required when app.storage.type=s3");
        });
    }
}
