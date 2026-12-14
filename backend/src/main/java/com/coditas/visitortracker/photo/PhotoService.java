package com.coditas.visitortracker.photo;

import com.coditas.visitortracker.common.ApiException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Iterator;
import java.util.Optional;
import java.util.UUID;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Never trusts the browser: type by magic bytes (JPEG, PNG or WebP), size cap, real decode, then re-encode as JPEG (removes
 * EXIF/GPS and any embedded payload). The JDK has no WebP decoder, so WebP is decoded by the TwelveMonkeys
 * {@code imageio-webp} reader (registered with ImageIO through its service-loader entry) and then handled exactly like PNG.
 * Image dimensions are read from the header first, so a decompression bomb is rejected before any pixel is decoded.
 */
@Service
public class PhotoService {
    public static final int MAX_BYTES = 3 * 1024 * 1024;
    private static final int MAX_SIDE = 1024, MIN_SIDE = 64;
    private static final long MAX_PIXELS = 40_000_000L;

    public record Stored(String key, String contentType) {}

    private final ObjectStore store;

    public PhotoService(ObjectStore store) {
        this.store = store;
        ImageIO.scanForPlugins(); // make sure the WebP reader is found even when the app runs from a nested (fat) jar
    }

    public Stored store(byte[] upload) {
        byte[] jpeg = normalise(upload);
        String key = "photos/" + UUID.randomUUID() + ".jpg";
        store.put(key, jpeg);
        return new Stored(key, "image/jpeg");
    }

    public Optional<byte[]> load(String key) { return store.get(key); }

    public void delete(String key) { if (key != null) store.delete(key); }

    byte[] normalise(byte[] in) {
        if (in == null || in.length == 0) throw ApiException.badRequest("PHOTO_REQUIRED", "A photo is required.");
        if (in.length > MAX_BYTES) throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PHOTO_TOO_LARGE", "The photo must be 3 MB or smaller.");
        boolean jpeg = in.length > 3 && (in[0] & 0xFF) == 0xFF && (in[1] & 0xFF) == 0xD8 && (in[2] & 0xFF) == 0xFF;
        boolean png = in.length > 8 && (in[0] & 0xFF) == 0x89 && in[1] == 'P' && in[2] == 'N' && in[3] == 'G';
        boolean webp = in.length > 12 && in[0] == 'R' && in[1] == 'I' && in[2] == 'F' && in[3] == 'F' && in[8] == 'W' && in[9] == 'E';
        if (!jpeg && !png && !webp)
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "PHOTO_TYPE", "The photo must be a JPEG, PNG or WebP image.");
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(in))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) throw bad();
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis);
                int w = reader.getWidth(0), h = reader.getHeight(0); // header only: guards against decompression bombs
                if (w < MIN_SIDE || h < MIN_SIDE) throw ApiException.badRequest("PHOTO_TOO_SMALL", "The photo is too small.");
                if ((long) w * h > MAX_PIXELS) throw ApiException.badRequest("PHOTO_TOO_BIG_DIMENSIONS", "The photo dimensions are too large.");
                BufferedImage img = reader.read(0);
                return encode(resize(img));
            } finally { reader.dispose(); }
        } catch (ApiException e) { throw e;
        } catch (Exception e) { throw bad(); }
    }

    private static ApiException bad() { return new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "PHOTO_INVALID", "The file is not a valid image."); }

    private static BufferedImage resize(BufferedImage src) {
        int w = src.getWidth(), h = src.getHeight();
        double scale = Math.min(1.0, (double) MAX_SIDE / Math.max(w, h));
        int nw = Math.max(1, (int) Math.round(w * scale)), nh = Math.max(1, (int) Math.round(h * scale));
        BufferedImage out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB); // RGB: drops alpha and metadata
        Graphics2D g = out.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, nw, nh);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, nw, nh, null);
        g.dispose();
        return out;
    }

    private static byte[] encode(BufferedImage img) throws Exception {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam p = writer.getDefaultWriteParam();
        p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        p.setCompressionQuality(0.85f);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (var ios = ImageIO.createImageOutputStream(bos)) {
            writer.setOutput(ios);
            writer.write(null, new IIOImage(img, null, null), p); // no metadata passed on purpose
        } finally { writer.dispose(); }
        return bos.toByteArray();
    }
}
