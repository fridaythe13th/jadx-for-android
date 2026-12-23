package io.jadxdroid;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.util.Collection;
import java.util.function.IntFunction;
import java.util.zip.Inflater;

/** Targets for the calls rewritten by buildSrc/JadxAndroidPatch. */
@SuppressWarnings("unused")
public final class Compat {
    private Compat() {
    }

    public static byte[] readAllBytes(InputStream in) throws IOException {
        return readNBytes(in, Integer.MAX_VALUE);
    }

    public static byte[] readNBytes(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(limit, 8192));
        byte[] buf = new byte[16384];
        int left = limit;
        while (left > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, left));
            if (n < 0) {
                break;
            }
            out.write(buf, 0, n);
            left -= n;
        }
        return out.toByteArray();
    }

    public static long transferTo(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[16384];
        long total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
            total += n;
        }
        return total;
    }

    public static String readString(Path p) throws IOException {
        return readString(p, StandardCharsets.UTF_8);
    }

    public static String readString(Path p, Charset cs) throws IOException {
        return new String(Files.readAllBytes(p), cs);
    }

    public static Path writeString(Path p, CharSequence s, OpenOption... opts) throws IOException {
        return writeString(p, s, StandardCharsets.UTF_8, opts);
    }

    public static Path writeString(Path p, CharSequence s, Charset cs, OpenOption... opts) throws IOException {
        return Files.write(p, s.toString().getBytes(cs), opts);
    }

    public static void setInput(Inflater inflater, ByteBuffer buf) {
        byte[] data = new byte[buf.remaining()];
        buf.get(data);
        inflater.setInput(data);
    }

    public static Object[] toArray(Collection<?> c, IntFunction<?> gen) {
        return c.toArray((Object[]) gen.apply(0));
    }

    /** Same output as jadx Res9patchStreamDecoder, using Bitmap instead of java.awt. */
    public static boolean decode9patch(Object unused, InputStream in, OutputStream out) {
        try {
            byte[] data = readAllBytes(in);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inScaled = false;
            Bitmap src = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            byte[] chunk = src == null ? null : src.getNinePatchChunk();
            if (chunk == null || chunk.length < 32) {
                return false;
            }
            ByteBuffer b = ByteBuffer.wrap(chunk).order(ByteOrder.nativeOrder());
            int nx = b.get(1) & 0xFF;
            int ny = b.get(2) & 0xFF;
            int padL = b.getInt(12);
            int padR = b.getInt(16);
            int padT = b.getInt(20);
            int padB = b.getInt(24);
            int w = src.getWidth();
            int h = src.getHeight();
            Bitmap dst = Bitmap.createBitmap(w + 2, h + 2, Bitmap.Config.ARGB_8888);
            new Canvas(dst).drawBitmap(src, 1, 1, null);
            hLine(dst, h + 1, padL + 1, w - padR);
            vLine(dst, w + 1, padT + 1, h - padB);
            for (int i = 0; i + 1 < nx; i += 2) {
                hLine(dst, 0, b.getInt(32 + i * 4) + 1, b.getInt(36 + i * 4));
            }
            int yOff = 32 + nx * 4;
            for (int i = 0; i + 1 < ny; i += 2) {
                vLine(dst, 0, b.getInt(yOff + i * 4) + 1, b.getInt(yOff + 4 + i * 4));
            }
            return dst.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (RuntimeException | IOException e) {
            return false;
        }
    }

    private static void hLine(Bitmap bm, int y, int from, int to) {
        for (int x = Math.max(0, from); x <= to && x < bm.getWidth(); x++) {
            bm.setPixel(x, y, Color.BLACK);
        }
    }

    private static void vLine(Bitmap bm, int x, int from, int to) {
        for (int y = Math.max(0, from); y <= to && y < bm.getHeight(); y++) {
            bm.setPixel(x, y, Color.BLACK);
        }
    }
}
