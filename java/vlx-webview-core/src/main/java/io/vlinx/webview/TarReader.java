package io.vlinx.webview;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Set;

/**
 * Minimal self-contained tar extractor used to unpack bundled host archives without third-party dependencies.
 *
 * <p>Supports the subset emitted by {@code native/host/package_native.py}: ustar/PAX archives containing
 * regular files, directories, and symlinks, with long paths stored in PAX extended headers ({@code path},
 * {@code linkpath}) or ustar {@code prefix}. Restores POSIX executable bits and rejects absolute paths,
 * {@code ..} traversal, and symlinks escaping the extraction root.
 */
final class TarReader {

    private static final int BLOCK = 512;

    private TarReader() {
    }

    static void extract(InputStream in, Path target) throws IOException {
        Path root = target.toAbsolutePath().normalize();
        boolean posix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
        byte[] header = new byte[BLOCK];
        String paxPath = null;
        String paxLink = null;
        while (true) {
            if (!readFully(in, header)) throw new EOFException("Unexpected EOF before tar entry header");
            if (isZero(header)) return;
            String name = string(header, 0, 100);
            long size = octal(header, 124, 12);
            int mode = (int) octal(header, 100, 8);
            char type = (char) header[156];
            String link = string(header, 157, 100);
            String prefix = string(header, 345, 155);
            if (!prefix.isEmpty()) name = prefix + "/" + name;
            switch (type) {
                case 'x' -> {
                    for (String[] kv : pax(readBytes(in, size))) {
                        if (kv[0].equals("path")) paxPath = kv[1];
                        if (kv[0].equals("linkpath")) paxLink = kv[1];
                    }
                    skipPadding(in, size);
                    continue;
                }
                case 'g' -> {
                    skip(in, size);
                    skipPadding(in, size);
                    continue;
                }
                default -> {
                }
            }
            if (paxPath != null) name = paxPath;
            if (paxLink != null) link = paxLink;
            paxPath = null;
            paxLink = null;
            Path out = inside(root, name);
            switch (type) {
                case '0', '\0', '7' -> {
                    Files.createDirectories(out.getParent());
                    try (OutputStream file = Files.newOutputStream(out)) {
                        copy(in, file, size);
                    }
                    skipPadding(in, size);
                    if (posix) Files.setPosixFilePermissions(out, permissions(mode));
                }
                case '5' -> {
                    Files.createDirectories(out);
                    skip(in, size);
                    skipPadding(in, size);
                }
                case '2' -> {
                    Path linkTarget = Path.of(link);
                    if (linkTarget.isAbsolute() || !out.getParent().resolve(linkTarget).normalize().startsWith(root)) {
                        throw new IOException("Symlink points outside target directory: " + name + " -> " + link);
                    }
                    Files.createDirectories(out.getParent());
                    Files.createSymbolicLink(out, linkTarget);
                    skip(in, size);
                    skipPadding(in, size);
                }
                default -> throw new IOException("Unsupported tar entry type '" + type + "': " + name);
            }
        }
    }

    private static Path inside(Path root, String name) throws IOException {
        while (name.startsWith("./")) name = name.substring(2);
        if (name.endsWith("/")) name = name.substring(0, name.length() - 1);
        Path relative = Path.of(name);
        Path resolved = root.resolve(relative).normalize();
        if (relative.isAbsolute() || !resolved.startsWith(root) || resolved.equals(root)) {
            throw new IOException("Invalid tar entry path: " + name);
        }
        return resolved;
    }

    private static Set<PosixFilePermission> permissions(int mode) {
        Set<PosixFilePermission> set = EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.GROUP_READ, PosixFilePermission.OTHERS_READ);
        if ((mode & 0100) != 0) {
            set.add(PosixFilePermission.OWNER_EXECUTE);
            set.add(PosixFilePermission.GROUP_EXECUTE);
            set.add(PosixFilePermission.OTHERS_EXECUTE);
        }
        return set;
    }

    /** Parses PAX records formatted as {@code "<length> <key>=<value>\n"}, where length covers the entire record. */
    private static java.util.List<String[]> pax(byte[] data) throws IOException {
        java.util.List<String[]> records = new java.util.ArrayList<>();
        int pos = 0;
        while (pos < data.length) {
            int space = pos;
            while (space < data.length && data[space] != ' ') space++;
            if (space >= data.length) throw new IOException("Malformed PAX extended header");
            int length = Integer.parseInt(new String(data, pos, space - pos, StandardCharsets.US_ASCII));
            String record = new String(data, space + 1, length - (space - pos) - 2, StandardCharsets.UTF_8);
            int eq = record.indexOf('=');
            if (eq > 0) records.add(new String[] {record.substring(0, eq), record.substring(eq + 1)});
            pos += length;
        }
        return records;
    }

    private static String string(byte[] b, int offset, int length) {
        int end = offset;
        while (end < offset + length && b[end] != 0) end++;
        return new String(b, offset, end - offset, StandardCharsets.UTF_8);
    }

    private static long octal(byte[] b, int offset, int length) throws IOException {
        String text = string(b, offset, length).trim();
        if (text.isEmpty()) return 0;
        try {
            return Long.parseLong(text, 8);
        } catch (NumberFormatException e) {
            throw new IOException("Invalid octal number in tar header: " + text);
        }
    }

    private static boolean isZero(byte[] b) {
        for (byte x : b) if (x != 0) return false;
        return true;
    }

    private static boolean readFully(InputStream in, byte[] buffer) throws IOException {
        int read = 0;
        while (read < buffer.length) {
            int n = in.read(buffer, read, buffer.length - read);
            if (n < 0) return false;
            read += n;
        }
        return true;
    }

    private static byte[] readBytes(InputStream in, long size) throws IOException {
        if (size > 1 << 20) throw new IOException("PAX extended header too large: " + size);
        byte[] data = new byte[(int) size];
        if (!readFully(in, data)) throw new EOFException("Unexpected EOF inside PAX extended header");
        return data;
    }

    private static void copy(InputStream in, OutputStream out, long size) throws IOException {
        byte[] buffer = new byte[1 << 16];
        long left = size;
        while (left > 0) {
            int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (n < 0) throw new EOFException("Unexpected EOF inside tar entry content");
            out.write(buffer, 0, n);
            left -= n;
        }
    }

    private static void skip(InputStream in, long size) throws IOException {
        copy(in, OutputStream.nullOutputStream(), size);
    }

    private static void skipPadding(InputStream in, long size) throws IOException {
        long rest = (BLOCK - size % BLOCK) % BLOCK;
        skip(in, rest);
    }
}
