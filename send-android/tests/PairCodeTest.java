import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * The scanner's two halves, off the phone.
 *
 * 1. PairCode.from - every shape a pairing QR code can hold, and the things
 *    that must be refused (the app's own download code above all, since it
 *    sits on the same screen of Riplox).
 * 2. Optional: with a folder of PNGs drawn the way Riplox Desktop draws them
 *    (make a folder with expect.tsv, newN.png, oldN.png, app.png), read each
 *    with the same ZXing reader and hints the app uses.
 *
 *   javac -cp <classes>;libs/zxing-core-3.5.3.jar -d <out> tests/PairCodeTest.java
 *   java  -cp <out>;<classes>;libs/zxing-core-3.5.3.jar PairCodeTest [png folder]
 */
public class PairCodeTest {

    static int passed, failed;

    static void check(String name, boolean ok) {
        if (ok) { passed++; } else { failed++; System.out.println("FAIL  " + name); }
    }

    public static void main(String[] args) throws Exception {
        Class<?> pc = Class.forName("com.xniperbuilds.sendtoriplox.PairCode");
        Method from = pc.getDeclaredMethod("from", String.class);
        from.setAccessible(true);

        String room = "252a5a9809f8e03041df329a00aa175f";
        String key = "KxPQgUGL2GyeeMS7WFMUm7cD5BjcGh7y1Mur865n1oU";
        String code = "-fqBX92NwWBR";
        String want = room + "." + key + "." + code;
        String link = "https://relay.xniperbuilds.com/p/" + room + "#k=" + key + "&c=" + code;

        check("bare code", want.equals(from.invoke(null, want)));
        check("bare code with spaces", want.equals(from.invoke(null, "  " + want + "\n")));
        check("pairing link with LAN", want.equals(from.invoke(null, link + "&l=192.168.1.5:47811")));
        check("pairing link without LAN", want.equals(from.invoke(null, link)));
        check("fragment order swapped", want.equals(from.invoke(null,
                "https://relay.xniperbuilds.com/p/" + room + "#c=" + code + "&k=" + key)));
        check("other relay host", want.equals(from.invoke(null,
                "http://localhost:8787/p/" + room + "#k=" + key + "&c=" + code)));
        check("riploxsend link", want.equals(from.invoke(null,
                "riploxsend://pair?c=" + want)));
        check("riploxsend link, encoded", want.equals(from.invoke(null,
                "riploxsend://pair?c=" + want.replace(".", "%2E"))));

        String[] refuse = {
            "https://relay.xniperbuilds.com/app.apk",
            "https://relay.xniperbuilds.com/p/" + room,
            "https://relay.xniperbuilds.com/p/" + room + "#k=" + key,
            "https://relay.xniperbuilds.com/p/" + room + "#c=" + code,
            "https://relay.xniperbuilds.com/x/" + room + "#k=" + key + "&c=" + code,
            "https://relay.xniperbuilds.com/p/NOTHEX#k=" + key + "&c=" + code,
            "https://relay.xniperbuilds.com/p/" + room + "#k=a.b&c=" + code,
            "riploxsend://pair?c=https://evil.example/p/" + room,
            "riploxsend://pair",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "WIFI:S:home;T:WPA;P:secret;;",
            "hello",
            "",
            room + "." + key,
        };
        for (String r : refuse) {
            check("refuse " + r, from.invoke(null, r) == null);
        }
        check("refuse null", from.invoke(null, (Object) null) == null);

        if (args.length > 0) {
            images(new File(args[0]), from);
        }
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static void images(File dir, Method from) throws Exception {
        Map<DecodeHintType, Object> hints = new EnumMap<DecodeHintType, Object>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);

        List<String> rows = Files.readAllLines(new File(dir, "expect.tsv").toPath(), StandardCharsets.UTF_8);
        int oldRead = 0;
        for (String row : rows) {
            if (row.trim().isEmpty()) continue;
            String[] f = row.split("\t");
            String got = read(new File(dir, "new" + f[0] + ".png"), hints);
            check("new QR " + f[0] + " reads as its link", f[2].equals(got));
            check("new QR " + f[0] + " pairs", f[1].equals(from.invoke(null, got)));
            if (read(new File(dir, "old" + f[0] + ".png"), hints) != null) oldRead++;
        }
        System.out.println("old cropped QR codes that could be read: " + oldRead + " of " + rows.size());
        check("old cropped QR codes are unreadable (the bug)", oldRead == 0);

        String app = read(new File(dir, "app.png"), hints);
        check("app QR reads", "https://relay.xniperbuilds.com/app.apk".equals(app));
        check("app QR is not taken as pairing", from.invoke(null, app) == null);
    }

    /**
     * The image as drawn, then once more as a second frame. ZXing misses about one
     * perfectly sharp synthetic code in thirty on a single frame (measured:
     * 194/200) and never the same one twice once the frame changes - the
     * scanner reads several frames a second, so a second frame is the honest
     * model of what it does.
     */
    static String read(File png, Map<DecodeHintType, Object> hints) {
        try {
            BufferedImage im = ImageIO.read(png);
            String first = read(im, hints);
            if (first != null) return first;
            // A second frame: a little bigger and a few degrees off square,
            // the way a hand-held phone actually sees the screen.
            int s = im.getWidth() * 2;
            BufferedImage big = new BufferedImage(s, s, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = big.createGraphics();
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, s, s);
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.rotate(Math.toRadians(4), s / 2.0, s / 2.0);
            int d = im.getWidth() * 3 / 2;
            g.drawImage(im, (s - d) / 2, (s - d) / 2, d, d, null);
            g.dispose();
            return read(big, hints);
        } catch (Exception e) {
            return null;
        }
    }

    static String read(BufferedImage im, Map<DecodeHintType, Object> hints) {
        try {
            int w = im.getWidth(), h = im.getHeight();
            int[] px = im.getRGB(0, 0, w, h, null, 0, w);
            return new QRCodeReader().decode(
                    new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w, h, px))), hints).getText();
        } catch (Exception e) {
            return null;
        }
    }
}
