package com.r57zone.sharefiles.ftp;

import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bildet virtuelle FTP-Pfade sicher auf Dateien unterhalb des freigegebenen Wurzelordners ab
 * und formatiert Verzeichnislisten. Kein Pfad kann den Wurzelordner verlassen.
 */
final class FtpFileSystem {

    /** Präfix temporärer Upload-Dateien (werden erst nach vollständigem Empfang umbenannt). */
    static final String TMP_PREFIX = ".~ftpupload-";

    private static final DateTimeFormatter MLSX_TIME =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter MONTH =
            DateTimeFormatter.ofPattern("MMM", Locale.US);
    private static final DateTimeFormatter HOUR_MIN =
            DateTimeFormatter.ofPattern("HH:mm", Locale.US);

    private final File root;
    private final String rootPath;
    /** Aktuell laufende temporäre Upload-Dateien (in Listen ausgeblendet). */
    private final Set<String> activeTemps = ConcurrentHashMap.newKeySet();

    FtpFileSystem(File rootDir) throws IOException {
        File c = rootDir.getCanonicalFile();
        if (!c.isDirectory()) {
            throw new IOException("Kein Ordner: " + rootDir);
        }
        root = c;
        rootPath = c.getPath();
    }

    File root() {
        return root;
    }

    // ------------------------------------------------------------------ Pfade

    /**
     * Wandelt ein (relatives oder absolutes) FTP-Pfadargument in einen normalisierten virtuellen
     * Pfad um ("/a/b", nie mit "." oder ".."). ".." oberhalb der Wurzel bleibt an der Wurzel.
     * Liefert null bei ungültigen Zeichen.
     */
    static String resolveVirtual(String cwd, String arg) {
        if (arg == null || arg.isEmpty()) {
            return cwd;
        }
        if (arg.indexOf('\0') >= 0) {
            return null;
        }
        // Windows-Clients senden teils Backslashes: wie Apache FtpServer als "/" behandeln.
        arg = arg.replace('\\', '/');
        String full = arg.startsWith("/") ? arg : cwd + "/" + arg;
        List<String> parts = new ArrayList<>();
        for (String seg : full.split("/")) {
            if (seg.isEmpty() || seg.equals(".")) {
                continue;
            }
            if (seg.equals("..")) {
                if (!parts.isEmpty()) {
                    parts.remove(parts.size() - 1);
                }
            } else {
                parts.add(seg);
            }
        }
        if (parts.isEmpty()) {
            return "/";
        }
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            sb.append('/').append(p);
        }
        return sb.toString();
    }

    private boolean isInside(File canonical) {
        String p = canonical.getPath();
        if (p.equals(rootPath)) {
            return true;
        }
        String prefix = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
        return p.startsWith(prefix);
    }

    /** Löst den Pfad vollständig auf (folgt Symlinks). Null, wenn das Ergebnis außerhalb liegt. */
    File resolveFollow(String vpath) {
        try {
            File f = vpath.equals("/") ? root : new File(root, vpath.substring(1));
            File c = f.getCanonicalFile();
            return isInside(c) ? c : null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Löst nur das Elternverzeichnis auf, die letzte Komponente bleibt unverändert. Wird für
     * Löschen/Umbenennen genutzt, damit ein Symlink selbst und nie sein Ziel betroffen ist.
     */
    File resolveNoFollow(String vpath) {
        if (vpath.equals("/")) {
            return root;
        }
        int i = vpath.lastIndexOf('/');
        String parentV = i == 0 ? "/" : vpath.substring(0, i);
        File parent = resolveFollow(parentV);
        if (parent == null) {
            return null;
        }
        return new File(parent, vpath.substring(i + 1));
    }

    boolean isRoot(File f) {
        return f.getPath().equals(rootPath);
    }

    void hideTemp(File tmp) {
        activeTemps.add(tmp.getPath());
    }

    void unhideTemp(File tmp) {
        activeTemps.remove(tmp.getPath());
    }

    // --------------------------------------------------------------- Auflisten

    /** Sortierte Kinder eines Ordners ohne aktive Temp-Dateien; null wenn nicht lesbar. */
    List<File> list(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            return null;
        }
        List<File> out = new ArrayList<>(kids.length);
        for (File k : kids) {
            if (!activeTemps.contains(k.getPath())) {
                out.add(k);
            }
        }
        out.sort(Comparator.comparing(File::getName));
        return out;
    }

    // -------------------------------------------------------------- Formatierung

    static String formatMlsxTime(long millis) {
        return MLSX_TIME.format(Instant.ofEpochMilli(millis));
    }

    /** Parst YYYYMMDDHHMMSS[.sss] (UTC). Liefert -1 bei ungültiger Eingabe. */
    static long parseMlsxTime(String s) {
        try {
            int dot = s.indexOf('.');
            String base = dot >= 0 ? s.substring(0, dot) : s;
            if (base.length() != 14) {
                return -1;
            }
            return LocalDateTime.parse(base, MLSX_TIME.withZone(null))
                    .toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** Zeile im Unix-"ls -l"-Format für LIST. */
    String listLine(File f, String name, boolean readOnly) {
        boolean dir = f.isDirectory();
        boolean r = f.canRead();
        boolean w = !readOnly && f.canWrite();
        StringBuilder mode = new StringBuilder(10);
        mode.append(dir ? 'd' : '-');
        mode.append(r ? 'r' : '-').append(w ? 'w' : '-').append(dir ? 'x' : '-');
        mode.append(r ? 'r' : '-').append('-').append(dir ? 'x' : '-');
        mode.append(r ? 'r' : '-').append('-').append(dir ? 'x' : '-');
        long size = dir ? 4096 : f.length();
        long mtime = f.lastModified();
        ZoneId zone = ZoneId.systemDefault();
        ZonedDateTime t = Instant.ofEpochMilli(mtime).atZone(zone);
        ZonedDateTime now = ZonedDateTime.now(zone);
        String date;
        if (t.isBefore(now.minusMonths(6)) || t.isAfter(now.plusHours(1))) {
            date = String.format(Locale.US, "%s %2d  %d", MONTH.format(t), t.getDayOfMonth(), t.getYear());
        } else {
            date = String.format(Locale.US, "%s %2d %s", MONTH.format(t), t.getDayOfMonth(), HOUR_MIN.format(t));
        }
        return String.format(Locale.US, "%s %3d %-8s %-8s %12d %s %s",
                mode, 1, "ftp", "ftp", size, date, name);
    }

    /** Zeile im MLSD/MLST-Format (RFC 3659) mit den gewählten Fakten. */
    String mlsxLine(File f, String name, Set<String> facts, boolean readOnly) {
        boolean dir = f.isDirectory();
        StringBuilder sb = new StringBuilder();
        if (facts.contains("type")) {
            sb.append("type=").append(dir ? "dir" : "file").append(';');
        }
        if (facts.contains("size")) {
            sb.append("size=").append(dir ? 4096 : f.length()).append(';');
        }
        if (facts.contains("modify")) {
            sb.append("modify=").append(formatMlsxTime(f.lastModified())).append(';');
        }
        if (facts.contains("perm")) {
            sb.append("perm=");
            boolean r = f.canRead();
            boolean w = !readOnly && f.canWrite();
            if (dir) {
                if (r) {
                    sb.append("el");
                }
                if (w) {
                    sb.append("mcpdf");
                }
            } else {
                if (r) {
                    sb.append('r');
                }
                if (w) {
                    sb.append("awdf");
                }
            }
            sb.append(';');
        }
        sb.append(' ').append(name);
        return sb.toString();
    }

    static List<String> defaultFacts() {
        return Arrays.asList("type", "size", "modify", "perm");
    }
}
