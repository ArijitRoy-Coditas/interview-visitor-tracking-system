package com.coditas.visitortracker.photo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.support.TestImages;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class PhotoServiceTest {
    /** In-memory store. */
    static class MemoryStore implements ObjectStore {
        final Map<String, byte[]> data = new HashMap<>();
        @Override public void put(String key, byte[] bytes) { data.put(key, bytes); }
        @Override public Optional<byte[]> get(String key) { return Optional.ofNullable(data.get(key)); }
        @Override public void delete(String key) { data.remove(key); }
        @Override public List<String> listKeys() { return new ArrayList<>(data.keySet()); }
    }

    final MemoryStore store = new MemoryStore();
    final PhotoService photos = new PhotoService(store);

    private static ApiException reject(Runnable r) {
        try { r.run(); } catch (ApiException e) { return e; }
        throw new AssertionError("expected the photo to be rejected");
    }

    private ApiException rejected(byte[] in) { return reject(() -> photos.normalise(in)); }

    private static BufferedImage decode(byte[] bytes) {
        try { return ImageIO.read(new ByteArrayInputStream(bytes)); } catch (IOException e) { throw new RuntimeException(e); }
    }

    private static void assertIsJpeg(byte[] out) {
        assertThat(out[0] & 0xFF).isEqualTo(0xFF);
        assertThat(out[1] & 0xFF).isEqualTo(0xD8);
        assertThat(out[2] & 0xFF).isEqualTo(0xFF);
    }

    /** Marker types (e.g. 0xE1 = APP1/EXIF, 0xFE = COM) of every segment before the start-of-scan. */
    private static List<Integer> jpegMarkers(byte[] jpeg) {
        List<Integer> markers = new ArrayList<>();
        int i = 2;
        while (i + 3 < jpeg.length && (jpeg[i] & 0xFF) == 0xFF) {
            int type = jpeg[i + 1] & 0xFF;
            markers.add(type);
            if (type == 0xDA) break; // start of scan: compressed data follows
            int len = ((jpeg[i + 2] & 0xFF) << 8) | (jpeg[i + 3] & 0xFF);
            i += 2 + len;
        }
        return markers;
    }

    // ---- accepted formats -----------------------------------------------------------------------------------------

    @Test
    void jpegIsAcceptedAndReEncodedAsJpeg() {
        byte[] in = TestImages.jpeg(320, 240);
        byte[] out = photos.normalise(in);
        assertIsJpeg(out);
        BufferedImage img = decode(out);
        assertThat(img.getWidth()).isEqualTo(320);
        assertThat(img.getHeight()).isEqualTo(240);
        assertThat(out).isNotEqualTo(in); // really re-encoded, not passed through
    }

    @Test
    void pngIsAcceptedAndReEncodedAsJpeg() {
        byte[] out = photos.normalise(TestImages.png(300, 200));
        assertIsJpeg(out);
        assertThat(decode(out).getWidth()).isEqualTo(300);
    }

    @Test
    void transparentPngAreasBecomeWhite() {
        byte[] out = photos.normalise(TestImages.pngHalfTransparent(200, 100));
        BufferedImage img = decode(out);
        int transparentSide = img.getRGB(5, 50), opaqueSide = img.getRGB(195, 5);
        for (int shift : new int[]{16, 8, 0}) assertThat((transparentSide >> shift) & 0xFF).isGreaterThan(235);
        assertThat((opaqueSide >> 16) & 0xFF).as("red background survives").isGreaterThan(150);
    }

    @Test
    void exifAndOtherMetadataAreStripped() {
        String secret = "GPS-LAT-12.9716-LON-77.5946-SECRET";
        byte[] in = TestImages.withExif(TestImages.jpeg(320, 240), secret);
        assertThat(TestImages.contains(in, secret)).as("fixture really carries the secret").isTrue();
        assertThat(jpegMarkers(in)).contains(0xE1, 0xFE);
        assertThat(decode(in)).as("fixture is still a decodable JPEG").isNotNull();

        byte[] out = photos.normalise(in);

        assertThat(TestImages.contains(out, secret)).isFalse();
        assertThat(TestImages.contains(out, "Exif")).isFalse();
        assertThat(jpegMarkers(out)).doesNotContain(0xE1, 0xFE, 0xED, 0xE2); // no EXIF/XMP, comment, IPTC or ICC segments
        assertThat(decode(out).getWidth()).isEqualTo(320);
    }

    @Test
    void largePicturesAreScaledDownToAtMost1024OnTheLongSide() {
        BufferedImage landscape = decode(photos.normalise(TestImages.jpeg(3000, 2000)));
        assertThat(landscape.getWidth()).isEqualTo(1024);
        assertThat(landscape.getHeight()).isEqualTo(683);

        BufferedImage portrait = decode(photos.normalise(TestImages.jpeg(1500, 3000)));
        assertThat(portrait.getHeight()).isEqualTo(1024);
        assertThat(portrait.getWidth()).isEqualTo(512);

        BufferedImage exact = decode(photos.normalise(TestImages.jpeg(1024, 768)));
        assertThat(exact.getWidth()).isEqualTo(1024);
        assertThat(exact.getHeight()).isEqualTo(768);

        BufferedImage small = decode(photos.normalise(TestImages.jpeg(100, 80)));
        assertThat(small.getWidth()).as("never upscaled").isEqualTo(100);
    }

    // ---- WebP -----------------------------------------------------------------------------------------------------

    @Test
    void lossyWebpIsDecodedAndReEncodedAsJpeg() {
        byte[] webp = TestImages.resource("photo-lossy-200x150.webp");
        assertThat(new String(webp, 0, 4)).isEqualTo("RIFF");
        assertThat(new String(webp, 8, 4)).isEqualTo("WEBP");
        byte[] out = photos.normalise(webp);
        assertIsJpeg(out);
        BufferedImage img = decode(out);
        assertThat(img.getWidth()).isEqualTo(200);
        assertThat(img.getHeight()).isEqualTo(150);
        // the picture is a red-to-green gradient: the top-left is dark-ish red/green mix, the bottom-right is bright. Not blank.
        int topLeft = img.getRGB(2, 2), bottomRight = img.getRGB(197, 147);
        assertThat(topLeft).isNotEqualTo(bottomRight);
        assertThat(((bottomRight >> 16) & 0xFF) + ((bottomRight >> 8) & 0xFF)).isGreaterThan(((topLeft >> 16) & 0xFF) + ((topLeft >> 8) & 0xFF) + 150);
    }

    @Test
    void losslessWebpWithAlphaIsFlattenedOntoWhite() {
        byte[] out = photos.normalise(TestImages.resource("photo-lossless-alpha-128x128.webp"));
        assertIsJpeg(out);
        BufferedImage img = decode(out);
        assertThat(img.getWidth()).isEqualTo(128);
        int transparent = img.getRGB(10, 64);
        for (int shift : new int[]{16, 8, 0}) assertThat((transparent >> shift) & 0xFF).isGreaterThan(235);
        assertThat(img.getRGB(120, 64)).as("opaque half keeps its colour").isNotEqualTo(transparent);
    }

    @Test
    void largeWebpIsResizedTo1024() {
        BufferedImage img = decode(photos.normalise(TestImages.resource("photo-large-2400x1800.webp")));
        assertThat(img.getWidth()).isEqualTo(1024);
        assertThat(img.getHeight()).isEqualTo(768);
    }

    @Test
    void tooSmallWebpIsRejected() {
        assertThat(rejected(TestImages.resource("tiny-40x40.webp")).code()).isEqualTo("PHOTO_TOO_SMALL");
    }

    @Test
    void truncatedWebpIsPhotoInvalid() {
        byte[] webp = TestImages.resource("photo-lossy-200x150.webp");
        for (int keep : new int[]{13, 20, 30, webp.length / 2, webp.length - 40}) {
            ApiException e = rejected(Arrays.copyOf(webp, keep));
            assertThat(e.code()).as("truncated to " + keep + " bytes").isIn("PHOTO_INVALID", "PHOTO_TYPE");
            assertThat(e.status()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        }
        assertThat(rejected(Arrays.copyOf(webp, webp.length / 2)).code()).isEqualTo("PHOTO_INVALID");
    }

    @Test
    void corruptWebpIsPhotoInvalid() {
        byte[] garbage = new byte[2000];
        new Random(7).nextBytes(garbage);
        System.arraycopy("RIFF".getBytes(), 0, garbage, 0, 4);
        System.arraycopy("WEBP".getBytes(), 0, garbage, 8, 4);
        ApiException e = rejected(garbage);
        assertThat(e.code()).isEqualTo("PHOTO_INVALID");
        assertThat(e.status()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);

        byte[] bitFlipped = TestImages.resource("photo-lossy-200x150.webp").clone();
        for (int i = 40; i < bitFlipped.length; i += 7) bitFlipped[i] ^= 0x5A;
        try { // may still decode to noise (that is legal); what must never happen is an unexpected exception type
            assertIsJpeg(photos.normalise(bitFlipped));
        } catch (ApiException ex) { assertThat(ex.code()).isEqualTo("PHOTO_INVALID"); }
    }

    @Test
    void aWebpClaimingHugeDimensionsIsRejectedWithoutDecoding() {
        byte[] webp = TestImages.resource("photo-lossy-200x150.webp").clone();
        // simple lossy WebP: "RIFF"+size+"WEBP"+"VP8 "+size = 20 bytes, then 3-byte frame tag, start code 9d 01 2a, width, height (14 bit LE)
        assertThat(webp[23] & 0xFF).isEqualTo(0x9D);
        webp[26] = (byte) 0xFF; webp[27] = 0x3F; // width 16383
        webp[28] = (byte) 0xFF; webp[29] = 0x3F; // height 16383
        ApiException e = rejected(webp);
        assertThat(e.code()).isEqualTo("PHOTO_TOO_BIG_DIMENSIONS");
        assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    // ---- rejections -----------------------------------------------------------------------------------------------

    @Test
    void nullAndEmptyAreRejectedAsMissing() {
        assertThat(rejected(null).code()).isEqualTo("PHOTO_REQUIRED");
        assertThat(rejected(new byte[0]).code()).isEqualTo("PHOTO_REQUIRED");
    }

    @Test
    void moreThanThreeMegabytesIs413() {
        byte[] big = new byte[PhotoService.MAX_BYTES + 1];
        big[0] = (byte) 0xFF; big[1] = (byte) 0xD8; big[2] = (byte) 0xFF;
        ApiException e = rejected(big);
        assertThat(e.status()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(e.code()).isEqualTo("PHOTO_TOO_LARGE");
    }

    @Test
    void exactlyThreeMegabytesIsStillAccepted() {
        byte[] jpeg = TestImages.jpeg(200, 200);
        byte[] padded = Arrays.copyOf(jpeg, PhotoService.MAX_BYTES); // trailing zero bytes after EOI are ignored by decoders
        assertIsJpeg(photos.normalise(padded));
    }

    @Test
    void filesWithTheWrongMagicBytesAreRejectedAs415() {
        byte[][] wrong = {
                "GIF89a-not-allowed-here".getBytes(),
                "%PDF-1.7 hello".getBytes(),
                "<html><script>alert(1)</script></html>".getBytes(),
                "BM......".getBytes(),
                new byte[]{0x50, 0x4B, 3, 4, 0, 0, 0, 0, 0, 0, 0, 0, 0},       // ZIP
                "RIFF\0\0\0\0WAVEfmt ".getBytes(),                              // RIFF but not WebP
                new byte[]{(byte) 0xFF, (byte) 0xD8, 0, 0, 0, 0},                // JPEG start without the third 0xFF
        };
        for (byte[] w : wrong) {
            ApiException e = rejected(w);
            assertThat(e.code()).isEqualTo("PHOTO_TYPE");
            assertThat(e.status()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        }
    }

    @Test
    void anImageRenamedFromAnotherFormatIsStillJudgedByItsBytesNotItsName() {
        // a GIF would be judged by its bytes whatever the browser says it is
        byte[] gif = TestImages.write(TestImages.picture(100, 100, false), "gif");
        assertThat(rejected(gif).code()).isEqualTo("PHOTO_TYPE");
    }

    @Test
    void garbageBehindAJpegHeaderIsPhotoInvalid() {
        byte[] junk = new byte[5000];
        new Random(1).nextBytes(junk);
        junk[0] = (byte) 0xFF; junk[1] = (byte) 0xD8; junk[2] = (byte) 0xFF; junk[3] = (byte) 0xE0;
        ApiException e = rejected(junk);
        assertThat(e.code()).isEqualTo("PHOTO_INVALID");
        assertThat(e.status()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
    }

    @Test
    void garbageBehindAPngHeaderIsPhotoInvalid() {
        byte[] junk = new byte[3000];
        new Random(2).nextBytes(junk);
        System.arraycopy(new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10}, 0, junk, 0, 8);
        assertThat(rejected(junk).code()).isEqualTo("PHOTO_INVALID");
    }

    @Test
    void aTruncatedJpegHeaderOnlyIsRejected() {
        byte[] jpeg = TestImages.jpeg(300, 300);
        assertThat(rejected(Arrays.copyOf(jpeg, 12)).code()).isEqualTo("PHOTO_INVALID");
    }

    @Test
    void imagesSmallerThan64PixelsOnEitherSideAreRejected() {
        for (int[] wh : new int[][]{{63, 63}, {63, 500}, {500, 63}, {1, 1}}) {
            assertThat(rejected(TestImages.png(wh[0], wh[1])).code()).as(wh[0] + "x" + wh[1]).isEqualTo("PHOTO_TOO_SMALL");
            assertThat(rejected(TestImages.jpeg(wh[0], wh[1])).code()).as(wh[0] + "x" + wh[1]).isEqualTo("PHOTO_TOO_SMALL");
        }
        assertIsJpeg(photos.normalise(TestImages.png(64, 64)));
        assertIsJpeg(photos.normalise(TestImages.jpeg(64, 400)));
    }

    @Test
    void aPngHeaderClaimingAstronomicalDimensionsIsRejectedBeforeDecoding() throws IOException {
        byte[] bomb = pngClaiming(50_000, 50_000);
        assertThat(bomb.length).as("a few dozen bytes: nothing like the pixel data it promises").isLessThan(200);
        ApiException e = rejected(bomb);
        assertThat(e.code()).isEqualTo("PHOTO_TOO_BIG_DIMENSIONS");
        assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        // just over the 40 megapixel line is refused too, just under it would be accepted by this guard
        assertThat(rejected(pngClaiming(7000, 6000)).code()).isEqualTo("PHOTO_TOO_BIG_DIMENSIONS");
    }

    @Test
    void aJpegWhoseHeaderClaimsHugeDimensionsIsRejectedBeforeDecoding() {
        byte[] jpeg = TestImages.jpeg(100, 100).clone();
        int sof = -1;
        for (int i = 2; i < jpeg.length - 9; i++) if ((jpeg[i] & 0xFF) == 0xFF && (jpeg[i + 1] & 0xFF) == 0xC0) { sof = i; break; }
        assertThat(sof).isGreaterThan(0);
        // SOF0: marker(2) length(2) precision(1) height(2) width(2)
        jpeg[sof + 5] = 0x4E; jpeg[sof + 6] = 0x20; // height 20000
        jpeg[sof + 7] = 0x4E; jpeg[sof + 8] = 0x20; // width 20000
        assertThat(rejected(jpeg).code()).isEqualTo("PHOTO_TOO_BIG_DIMENSIONS");
    }

    // ---- store / load / delete -------------------------------------------------------------------------------------

    @Test
    void storeWritesARandomKeyedJpegAndLoadAndDeleteWork() {
        PhotoService.Stored a = photos.store(TestImages.png(200, 200));
        PhotoService.Stored b = photos.store(TestImages.png(200, 200));
        assertThat(a.contentType()).isEqualTo("image/jpeg");
        assertThat(a.key()).matches("photos/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.jpg").isNotEqualTo(b.key());
        assertIsJpeg(photos.load(a.key()).orElseThrow());
        photos.delete(a.key());
        assertThat(photos.load(a.key())).isEmpty();
        assertThat(store.listKeys()).containsExactly(b.key());
        photos.delete(null); // harmless
    }

    @Test
    void aRejectedPhotoIsNeverStored() {
        assertThatThrownBy(() -> photos.store("nope".getBytes())).isInstanceOf(ApiException.class);
        assertThat(store.listKeys()).isEmpty();
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    /** A structurally valid PNG (signature, IHDR, one tiny IDAT, IEND) whose IHDR claims w x h pixels. */
    private static byte[] pngClaiming(int w, int h) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10});
        ByteBuffer ihdr = ByteBuffer.allocate(13).putInt(w).putInt(h).put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0);
        chunk(out, "IHDR", ihdr.array());
        ByteArrayOutputStream z = new ByteArrayOutputStream();
        try (DeflaterOutputStream d = new DeflaterOutputStream(z)) { d.write(new byte[]{0}); }
        chunk(out, "IDAT", z.toByteArray());
        chunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void chunk(ByteArrayOutputStream out, String type, byte[] data) throws IOException {
        out.write(ByteBuffer.allocate(4).putInt(data.length).array());
        byte[] t = type.getBytes();
        out.write(t);
        out.write(data);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(data);
        out.write(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
    }
}
