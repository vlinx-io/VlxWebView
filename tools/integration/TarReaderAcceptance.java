package io.vlinx.webview;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Tar reader used to unpack host archives: PAX long paths, symlinks, executable bit, and rejecting entries that escape the target directory.
 * Does not require a host executable. Argument is an empty working directory.
 */
public final class TarReaderAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        Path work = Path.of(args[0]).toAbsolutePath();
        Files.createDirectories(work);
        String longName = "a/" + "x".repeat(150) + "/file.txt";

        Tar ok = new Tar();
        ok.dir("a", 0755);
        ok.file("a/run.sh", "#!/bin/sh\n", 0755);
        ok.pax("path", longName);
        ok.file("ignored-by-pax", "long", 0644);
        ok.symlink("a/link", "run.sh");
        TarReader.extract(ok.stream(), work.resolve("ok"));
        check("regular file contents match", Files.readString(work.resolve("ok/a/run.sh")).equals("#!/bin/sh\n"));
        check("PAX extended header long path takes effect", Files.readString(work.resolve("ok/" + longName)).equals("long"));
        check("symbolic link restored as symlink", Files.isSymbolicLink(work.resolve("ok/a/link"))
                && Files.readSymbolicLink(work.resolve("ok/a/link")).toString().equals("run.sh"));
        if (!System.getProperty("os.name").toLowerCase().contains("win")) {
            check("executable bit preserved", Files.isExecutable(work.resolve("ok/a/run.sh")));
        }

        for (String[] bad : new String[][] {{"file", "../evil.txt"}, {"file", "/abs.txt"}, {"link", "../../outside"}}) {
            Tar tar = new Tar();
            if (bad[0].equals("file")) tar.file(bad[1], "x", 0644);
            else tar.symlink("a/link", bad[1]);
            try {
                TarReader.extract(tar.stream(), work.resolve("bad"));
                check("rejects entry escaping target directory: " + bad[1], false);
            } catch (IOException e) {
                check("rejects entry escaping target directory: " + bad[1], !Files.exists(work.resolve("evil.txt")));
            }
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }

    /** Minimal ustar/PAX writer for tests. */
    static final class Tar {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        void dir(String name, int mode) { entry(name, '5', mode, "", new byte[0]); }

        void file(String name, String content, int mode) { entry(name, '0', mode, "", content.getBytes(StandardCharsets.UTF_8)); }

        void symlink(String name, String target) { entry(name, '2', 0777, target, new byte[0]); }

        void pax(String key, String value) {
            String body = " " + key + "=" + value + "\n";
            int length = body.length() + 1;
            while (String.valueOf(length).length() + body.length() != length) length = String.valueOf(length).length() + body.length();
            entry("PaxHeader", 'x', 0644, "", (length + body).getBytes(StandardCharsets.UTF_8));
        }

        private void entry(String name, char type, int mode, String link, byte[] data) {
            byte[] h = new byte[512];
            put(h, 0, name, 100);
            put(h, 100, String.format("%07o", mode), 8);
            put(h, 108, "0000000", 8);
            put(h, 116, "0000000", 8);
            put(h, 124, String.format("%011o", data.length), 12);
            put(h, 136, "00000000000", 12);
            h[156] = (byte) type;
            put(h, 157, link, 100);
            put(h, 257, "ustar", 6);
            put(h, 263, "00", 2);
            for (int i = 148; i < 156; i++) h[i] = ' ';
            int sum = 0;
            for (byte b : h) sum += b & 0xff;
            put(h, 148, String.format("%06o", sum), 7);
            out.writeBytes(h);
            out.writeBytes(data);
            out.writeBytes(new byte[(512 - data.length % 512) % 512]);
        }

        private static void put(byte[] h, int offset, String s, int max) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            System.arraycopy(b, 0, h, offset, Math.min(b.length, max));
        }

        ByteArrayInputStream stream() {
            out.writeBytes(new byte[1024]);
            return new ByteArrayInputStream(out.toByteArray());
        }
    }
}
