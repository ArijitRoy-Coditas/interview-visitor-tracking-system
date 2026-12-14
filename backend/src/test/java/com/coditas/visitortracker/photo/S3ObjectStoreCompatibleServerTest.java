package com.coditas.visitortracker.photo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.coditas.visitortracker.common.AppProperties;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteBucketRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;

/**
 * The real adapter and real S3Client wiring against an S3-compatible server (MinIO, adobe/s3mock, localstack ...).
 * SKIPPED unless one answers at S3_TEST_ENDPOINT (default http://localhost:19090). Credentials: S3_TEST_ACCESS_KEY /
 * S3_TEST_SECRET_KEY (default minioadmin/minioadmin123). Uses a throw-away bucket that it creates and removes.
 *
 * <pre>docker run --rm -d -p 19090:9090 adobe/s3mock        # or any MinIO/S3 endpoint</pre>
 */
class S3ObjectStoreCompatibleServerTest {
    static final String ENDPOINT = env("S3_TEST_ENDPOINT", "http://localhost:19090");
    static final String ACCESS = env("S3_TEST_ACCESS_KEY", "minioadmin");
    static final String SECRET = env("S3_TEST_SECRET_KEY", "minioadmin123");
    static final String BUCKET = "vt-test-" + UUID.randomUUID().toString().substring(0, 8);

    static S3Client client;
    static S3ObjectStore store;

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    private static boolean reachable() {
        try {
            HttpURLConnection c = (HttpURLConnection) URI.create(ENDPOINT).toURL().openConnection();
            c.setConnectTimeout(1500);
            c.setReadTimeout(1500);
            c.getResponseCode(); // any HTTP answer (even 403/404) means a server is there
            return true;
        } catch (Exception e) { return false; }
    }

    @BeforeAll
    static void connect() {
        assumeTrue(reachable(), "no S3-compatible server at " + ENDPOINT + " - skipping (start MinIO/s3mock and set S3_TEST_ENDPOINT)");
        AppProperties props = new AppProperties("http://x", 1, 1000, 1000, 1000, ".", "k", "s", null, null,
                new AppProperties.Storage("s3", new AppProperties.S3(BUCKET, "us-east-1", ENDPOINT, true, ACCESS, SECRET)));
        client = new ObjectStoreConfig().s3Client(props); // the production wiring
        client.createBucket(CreateBucketRequest.builder().bucket(BUCKET).build());
        store = (S3ObjectStore) new ObjectStoreConfig().s3ObjectStore(client, props);
    }

    @AfterAll
    static void cleanUp() {
        if (client == null) return;
        try {
            for (String k : store.listKeys()) store.delete(k);
            client.deleteBucket(DeleteBucketRequest.builder().bucket(BUCKET).build());
        } finally { client.close(); }
    }

    @Test
    void putGetDeleteRoundTrip() {
        byte[] bytes = new byte[2048];
        new java.util.Random(5).nextBytes(bytes);
        String key = "photos/" + UUID.randomUUID() + ".jpg";
        store.put(key, bytes);
        assertThat(store.get(key)).hasValue(bytes);
        assertThat(store.listKeys()).contains(key);
        store.delete(key);
        assertThat(store.get(key)).isEmpty();
        assertThat(store.listKeys()).doesNotContain(key);
        store.delete(key); // deleting a missing key is harmless
    }

    @Test
    void missingKeyIsEmptyNotAnError() {
        assertThat(store.get("photos/never-existed.jpg")).isEmpty();
    }

    @Test
    void objectsAreStoredWithJpegContentTypeAndServerSideEncryptionWhereTheServerReportsIt() {
        String key = "photos/" + UUID.randomUUID() + ".jpg";
        store.put(key, new byte[]{1, 2, 3});
        var head = client.headObject(HeadObjectRequest.builder().bucket(BUCKET).key(key).build());
        assertThat(head.contentType()).isEqualTo("image/jpeg");
        assertThat(head.contentLength()).isEqualTo(3L);
        if (head.serverSideEncryption() != null) assertThat(head.serverSideEncryption()).isEqualTo(ServerSideEncryption.AES256); // not all emulators report SSE
        assertThat(client.getObject(GetObjectRequest.builder().bucket(BUCKET).key(key).build()).response().contentLength()).isEqualTo(3L);
        store.delete(key);
    }

    @Test
    void listKeysPaginatesBeyondOneThousandObjects() {
        Set<String> expected = new HashSet<>();
        for (int i = 0; i < 1003; i++) {
            String key = "bulk/k" + String.format("%04d", i) + ".jpg";
            store.put(key, new byte[]{(byte) i});
            expected.add(key);
        }
        List<String> keys = store.listKeys();
        assertThat(keys).containsAll(expected);
        assertThat(keys.stream().filter(k -> k.startsWith("bulk/"))).hasSize(1003).doesNotHaveDuplicates();
        expected.forEach(store::delete);
    }
}
