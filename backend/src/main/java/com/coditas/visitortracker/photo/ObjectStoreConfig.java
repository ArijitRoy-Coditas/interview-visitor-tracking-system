package com.coditas.visitortracker.photo;

import com.coditas.visitortracker.common.AppProperties;
import java.net.URI;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

/** Wires the S3 adapter only when {@code app.storage.type=s3}. */
@Configuration
@ConditionalOnProperty(name = "app.storage.type", havingValue = "s3")
public class ObjectStoreConfig {

    @Bean(destroyMethod = "close")
    public S3Client s3Client(AppProperties props) {
        AppProperties.S3 c = props.storage().s3();
        AwsCredentialsProvider creds = notBlank(c.accessKey()) && notBlank(c.secretKey())
                ? StaticCredentialsProvider.create(AwsBasicCredentials.create(c.accessKey(), c.secretKey()))
                : DefaultCredentialsProvider.create();
        var b = S3Client.builder()
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .region(Region.of(c.region() == null || c.region().isBlank() ? "us-east-1" : c.region()))
                .credentialsProvider(creds)
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(c.pathStyleAccess()).build())
                // keep S3-compatible stores (MinIO, Ceph, ...) happy: only send/verify checksums when the API requires them
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED);
        if (notBlank(c.endpoint())) b.endpointOverride(URI.create(c.endpoint().trim()));
        return b.build();
    }

    @Bean
    public ObjectStore s3ObjectStore(S3Client client, AppProperties props) {
        return new S3ObjectStore(client, props.storage().s3().bucket());
    }

    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }
}
