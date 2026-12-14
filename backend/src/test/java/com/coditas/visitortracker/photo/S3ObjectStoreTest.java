package com.coditas.visitortracker.photo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;

/** The S3 adapter against a mocked S3Client (the real wire is covered by S3ObjectStoreMinioTest when MinIO is reachable). */
class S3ObjectStoreTest {
    final S3Client s3 = mock(S3Client.class);
    final S3ObjectStore store = new S3ObjectStore(s3, "photos-bucket");

    @Test
    void putSendsAPrivateServerSideEncryptedJpegObject() throws IOException {
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenReturn(PutObjectResponse.builder().build());
        byte[] bytes = {1, 2, 3, 4, 5};

        store.put("photos/abc.jpg", bytes);

        ArgumentCaptor<PutObjectRequest> req = ArgumentCaptor.forClass(PutObjectRequest.class);
        ArgumentCaptor<RequestBody> body = ArgumentCaptor.forClass(RequestBody.class);
        verify(s3).putObject(req.capture(), body.capture());
        PutObjectRequest r = req.getValue();
        assertThat(r.bucket()).isEqualTo("photos-bucket");
        assertThat(r.key()).isEqualTo("photos/abc.jpg");
        assertThat(r.serverSideEncryption()).isEqualTo(ServerSideEncryption.AES256);
        assertThat(r.contentType()).isEqualTo("image/jpeg");
        assertThat(r.contentLength()).isEqualTo(5L);
        assertThat(r.acl()).as("no ACL header: objects stay private by default / bucket policy").isNull();
        assertThat(body.getValue().contentStreamProvider().newStream().readAllBytes()).isEqualTo(bytes);
    }

    @Test
    void getReturnsTheBytes() {
        when(s3.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), new byte[]{9, 8, 7}));
        assertThat(store.get("photos/abc.jpg")).hasValue(new byte[]{9, 8, 7});
        ArgumentCaptor<GetObjectRequest> req = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(s3).getObjectAsBytes(req.capture());
        assertThat(req.getValue().bucket()).isEqualTo("photos-bucket");
        assertThat(req.getValue().key()).isEqualTo("photos/abc.jpg");
    }

    @Test
    void getOfAMissingKeyIsEmptyForBothWaysS3ReportsIt() {
        when(s3.getObjectAsBytes(any(GetObjectRequest.class))).thenThrow(NoSuchKeyException.builder().message("nope").build());
        assertThat(store.get("photos/missing.jpg")).isEmpty();
        when(s3.getObjectAsBytes(any(GetObjectRequest.class))).thenThrow((S3Exception) S3Exception.builder().statusCode(404).message("Not Found").build());
        assertThat(store.get("photos/missing.jpg")).isEmpty();
    }

    @Test
    void otherS3ErrorsAreNotSwallowed() {
        when(s3.getObjectAsBytes(any(GetObjectRequest.class))).thenThrow((S3Exception) S3Exception.builder().statusCode(403).message("Access Denied").build());
        assertThatThrownBy(() -> store.get("photos/x.jpg")).isInstanceOf(S3Exception.class).hasMessageContaining("Access Denied");
        when(s3.getObjectAsBytes(any(GetObjectRequest.class))).thenThrow((S3Exception) S3Exception.builder().statusCode(500).message("boom").build());
        assertThatThrownBy(() -> store.get("photos/x.jpg")).isInstanceOf(S3Exception.class);
    }

    @Test
    void deleteTargetsTheBucketAndKey() {
        when(s3.deleteObject(any(DeleteObjectRequest.class))).thenReturn(DeleteObjectResponse.builder().build());
        store.delete("photos/abc.jpg");
        ArgumentCaptor<DeleteObjectRequest> req = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3).deleteObject(req.capture());
        assertThat(req.getValue().bucket()).isEqualTo("photos-bucket");
        assertThat(req.getValue().key()).isEqualTo("photos/abc.jpg");
    }

    private static ListObjectsV2Response page(boolean truncated, String next, String... keys) {
        return ListObjectsV2Response.builder().isTruncated(truncated).nextContinuationToken(next)
                .contents(java.util.Arrays.stream(keys).map(k -> S3Object.builder().key(k).build()).toList()).build();
    }

    @Test
    void listKeysFollowsContinuationTokensAcrossPages() {
        when(s3.listObjectsV2(any(ListObjectsV2Request.class))).thenAnswer(inv -> {
            ListObjectsV2Request r = inv.getArgument(0);
            assertThat(r.bucket()).isEqualTo("photos-bucket");
            if (r.continuationToken() == null) return page(true, "t1", "a.jpg", "b.jpg");
            if (r.continuationToken().equals("t1")) return page(true, "t2", "c.jpg");
            if (r.continuationToken().equals("t2")) return page(false, null, "d.jpg", "e.jpg");
            throw new AssertionError("unexpected token " + r.continuationToken());
        });
        assertThat(store.listKeys()).containsExactly("a.jpg", "b.jpg", "c.jpg", "d.jpg", "e.jpg");
        verify(s3, times(3)).listObjectsV2(any(ListObjectsV2Request.class));
    }

    @Test
    void listKeysOnASinglePageAndOnAnEmptyBucket() {
        when(s3.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(page(false, null, "only.jpg"));
        assertThat(store.listKeys()).containsExactly("only.jpg");
        when(s3.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(ListObjectsV2Response.builder().isTruncated(false).build());
        assertThat(store.listKeys()).isEqualTo(List.of());
    }

    @Test
    void aMissingBucketNameFailsFast() {
        assertThatThrownBy(() -> new S3ObjectStore(s3, "")).isInstanceOf(IllegalStateException.class).hasMessageContaining("bucket");
        assertThatThrownBy(() -> new S3ObjectStore(s3, null)).isInstanceOf(IllegalStateException.class);
        verify(s3, never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));
    }
}
