package com.coditas.visitortracker.support;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;

/** Builds small real images (JPEG/PNG) in memory and loads the WebP fixtures from src/test/resources/photos. */
public final class TestImages {
    private TestImages() {}

    public static BufferedImage picture(int w, int h, boolean alpha) {
        BufferedImage img = new BufferedImage(w, h, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(200, 30, 30));
        g.fillRect(0, 0, w, h);
        g.setColor(new Color(30, 30, 200));
        g.fillOval(w / 4, h / 4, Math.max(1, w / 2), Math.max(1, h / 2));
        g.dispose();
        return img;
    }

    public static byte[] jpeg(int w, int h) { return write(picture(w, h, false), "jpg"); }
    public static byte[] png(int w, int h) { return write(picture(w, h, false), "png"); }

    /** PNG whose left half is fully transparent. */
    public static byte[] pngHalfTransparent(int w, int h) {
        BufferedImage img = picture(w, h, true);
        for (int y = 0; y < h; y++) for (int x = 0; x < w / 2; x++) img.setRGB(x, y, 0x00000000);
        return write(img, "png");
    }

    public static byte[] write(BufferedImage img, String format) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (!ImageIO.write(img, format, bos)) throw new IllegalStateException("no writer for " + format);
            return bos.toByteArray();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public static byte[] resource(String name) {
        try (InputStream in = TestImages.class.getResourceAsStream("/photos/" + name)) {
            if (in == null) throw new IllegalStateException("missing test resource photos/" + name);
            return in.readAllBytes();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    /** Inserts an APP1 "Exif" segment (with a fake GPS string) and a COM segment right after the JPEG's SOI marker. */
    public static byte[] withExif(byte[] jpeg, String secret) {
        byte[] exif = ("Exif\0\0" + secret).getBytes(StandardCharsets.ISO_8859_1);
        byte[] comment = ("comment:" + secret).getBytes(StandardCharsets.ISO_8859_1);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2); // SOI
        out.write(0xFF); out.write(0xE1); out.write((exif.length + 2) >> 8); out.write((exif.length + 2) & 0xFF); out.writeBytes(exif);
        out.write(0xFF); out.write(0xFE); out.write((comment.length + 2) >> 8); out.write((comment.length + 2) & 0xFF); out.writeBytes(comment);
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    public static boolean contains(byte[] haystack, String needle) {
        return indexOf(haystack, needle.getBytes(StandardCharsets.ISO_8859_1)) >= 0;
    }

    private static int indexOf(byte[] h, byte[] n) {
        outer:
        for (int i = 0; i <= h.length - n.length; i++) {
            for (int j = 0; j < n.length; j++) if (h[i + j] != n[j]) continue outer;
            return i;
        }
        return -1;
    }
}
