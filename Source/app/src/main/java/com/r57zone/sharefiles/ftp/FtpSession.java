package com.r57zone.sharefiles.ftp;

import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Eine FTP-Steuerverbindung. Befehle werden strikt nacheinander verarbeitet; Datenübertragungen
 * laufen in einem eigenen Thread, damit ABOR/STAT/NOOP/QUIT währenddessen beantwortet werden.
 */
final class FtpSession implements Runnable {

    private static final int MAX_LINE = 8192;
    private static final long IDLE_TIMEOUT_MS = 15 * 60 * 1000L;
    private static final int CONTROL_POLL_MS = 60_000;
    private static final int DATA_TIMEOUT_MS = 120_000;
    private static final int CONNECT_TIMEOUT_MS = 30_000;
    private static final int BUF_SIZE = 64 * 1024;
    private static final int MAX_LOGIN_FAILURES = 3;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final FtpServer server;
    private final FtpServer.Config cfg;
    private final FtpFileSystem fs;
    private final Socket control;
    private final InetAddress peer;
    private final InetAddress local;

    private InputStream in;
    private OutputStream out;
    private final ByteArrayOutputStream lineBuf = new ByteArrayOutputStream();
    private boolean lineOverflow;

    private volatile boolean closed;
    private volatile long lastActivity = System.currentTimeMillis();

    // Sitzungszustand (nur vom Steuer-Thread verändert)
    private String cwd = "/";
    private boolean loggedIn;
    private String pendingUser;
    private int loginFailures;
    private long restOffset;
    private File renameFrom;
    private String renameFromVirtual;
    private ServerSocket pasv;
    private InetSocketAddress activeAddr;
    private boolean epsvAll;
    private boolean binaryType = true;
    private Set<String> mlstFacts = new LinkedHashSet<>(FtpFileSystem.defaultFacts());
    private volatile Transfer transfer;

    FtpSession(FtpServer server, FtpServer.Config cfg, FtpFileSystem fs, Socket control) {
        this.server = server;
        this.cfg = cfg;
        this.fs = fs;
        this.control = control;
        this.peer = normalize(control.getInetAddress());
        this.local = normalize(control.getLocalAddress());
    }

    /**
     * Android liefert bei Dual-Stack-Sockets teils IPv4-gemappte IPv6-Adressen (::ffff:a.b.c.d).
     * Diese werden zu echten IPv4-Adressen, sonst scheitern PASV und der Peer-Vergleich.
     */
    static InetAddress normalize(InetAddress a) {
        if (a instanceof java.net.Inet6Address) {
            byte[] b = a.getAddress();
            boolean mapped = b.length == 16 && b[10] == (byte) 0xFF && b[11] == (byte) 0xFF;
            for (int i = 0; mapped && i < 10; i++) {
                mapped = b[i] == 0;
            }
            if (mapped) {
                try {
                    return InetAddress.getByAddress(Arrays.copyOfRange(b, 12, 16));
                } catch (java.net.UnknownHostException ignored) {
                }
            }
        }
        return a;
    }

    // ================================================================== Hauptschleife

    @Override
    public void run() {
        try {
            control.setSoTimeout(CONTROL_POLL_MS);
            control.setKeepAlive(true);
            control.setTcpNoDelay(true);
            in = new java.io.BufferedInputStream(control.getInputStream(), 4096);
            out = control.getOutputStream();
            server.log("[" + peer.getHostAddress() + "] verbunden");
            reply(220, "ShareFiles FTP server ready.");
            while (!closed) {
                String line;
                try {
                    line = readLine();
                } catch (SocketTimeoutException e) {
                    Transfer t = transfer;
                    if (t != null && t.isRunning()) {
                        continue;
                    }
                    if (System.currentTimeMillis() - lastActivity > IDLE_TIMEOUT_MS) {
                        reply(421, "Timeout - closing control connection.");
                        break;
                    }
                    continue;
                }
                if (line == null) {
                    break;
                }
                lastActivity = System.currentTimeMillis();
                if (lineOverflow) {
                    lineOverflow = false;
                    reply(500, "Command line too long.");
                    continue;
                }
                try {
                    handle(line);
                } catch (IOException e) {
                    throw e;
                } catch (RuntimeException e) {
                    server.log("Interner Fehler bei '" + safeForLog(line) + "': " + e);
                    reply(451, "Requested action aborted: local error in processing.");
                }
            }
        } catch (IOException e) {
            server.log("[" + (peer == null ? "?" : peer.getHostAddress()) + "] Verbindung beendet: " + e);
        } finally {
            cleanup();
        }
    }

    void close() {
        closed = true;
        FtpServer.closeQuietly(control);
        Transfer t = transfer;
        if (t != null) {
            t.abort();
        }
    }

    private void cleanup() {
        closed = true;
        Transfer t = transfer;
        if (t != null) {
            t.abort();
            t.awaitDone(3000);
        }
        closeDataSetup();
        FtpServer.closeQuietly(control);
        server.sessionEnded(this);
        server.log("[" + (peer == null ? "?" : peer.getHostAddress()) + "] getrennt");
    }

    // ================================================================== Ein-/Ausgabe

    /** Liest eine Befehlszeile (CRLF oder LF). Telnet-Sequenzen werden verworfen. */
    private String readLine() throws IOException {
        while (true) {
            int b = in.read();
            if (b < 0) {
                return null;
            }
            if (b == 255) { // Telnet IAC
                int c = in.read();
                if (c < 0) {
                    return null;
                }
                if (c == 255) {
                    appendLineByte(255);
                } else if (c >= 251 && c <= 254) { // WILL/WONT/DO/DONT + Option
                    if (in.read() < 0) {
                        return null;
                    }
                }
                continue;
            }
            if (b == '\n') {
                byte[] raw = lineBuf.toByteArray();
                lineBuf.reset();
                int len = raw.length;
                if (len > 0 && raw[len - 1] == '\r') {
                    len--;
                }
                return new String(raw, 0, len, StandardCharsets.UTF_8);
            }
            appendLineByte(b);
        }
    }

    private void appendLineByte(int b) {
        if (lineBuf.size() >= MAX_LINE) {
            lineOverflow = true;
            return;
        }
        lineBuf.write(b);
    }

    private void reply(int code, String text) throws IOException {
        writeRaw(code + " " + oneLine(text) + "\r\n");
    }

    private void replyMulti(int code, String first, List<String> lines, String last)
            throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append(code).append('-').append(oneLine(first)).append("\r\n");
        for (String l : lines) {
            sb.append(' ').append(oneLine(l)).append("\r\n");
        }
        sb.append(code).append(' ').append(oneLine(last)).append("\r\n");
        writeRaw(sb.toString());
    }

    private static String oneLine(String s) {
        return s.replace('\r', ' ').replace('\n', ' ');
    }

    private synchronized void writeRaw(String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.UTF_8));
        out.flush();
        String t = s.endsWith("\r\n") ? s.substring(0, s.length() - 2) : s;
        server.log("[" + peer.getHostAddress() + "] < " + t.replace("\r\n", " | "));
    }

    /** Antwort aus dem Transfer-Thread: Fehler beim Schreiben sind dort unkritisch. */
    private void replyQuiet(int code, String text) {
        try {
            reply(code, text);
        } catch (IOException ignored) {
            close();
        }
    }

    private static String safeForLog(String line) {
        return line.regionMatches(true, 0, "PASS", 0, 4) ? "PASS ****" : line;
    }

    // ================================================================== Befehle

    private void handle(String line) throws IOException {
        server.log("[" + peer.getHostAddress() + "] > " + safeForLog(line));
        String cmd;
        String arg;
        int sp = line.indexOf(' ');
        if (sp < 0) {
            cmd = line;
            arg = "";
        } else {
            cmd = line.substring(0, sp);
            arg = line.substring(sp + 1);
        }
        cmd = cmd.toUpperCase(Locale.ROOT);
        if (cmd.isEmpty()) {
            reply(500, "Syntax error, command unrecognized.");
            return;
        }

        // Während einer Übertragung nur ABOR/STAT/NOOP/QUIT sofort bearbeiten.
        Transfer t = transfer;
        if (t != null && t.isRunning()) {
            switch (cmd) {
                case "ABOR":
                    t.abort();
                    t.awaitDone(10_000);
                    reply(226, "Abort successful.");
                    return;
                case "NOOP":
                    reply(200, "NOOP ok.");
                    return;
                case "STAT":
                    if (arg.isEmpty()) {
                        sendStatus();
                        return;
                    }
                    t.awaitDone(Long.MAX_VALUE);
                    break;
                case "QUIT":
                    t.abort();
                    t.awaitDone(10_000);
                    reply(221, "Goodbye.");
                    closed = true;
                    return;
                default:
                    t.awaitDone(Long.MAX_VALUE);
                    break;
            }
        }

        // RNFR gilt nur für den unmittelbar folgenden RNTO, REST nur für RETR/STOR.
        File savedRename = renameFrom;
        String savedRenameV = renameFromVirtual;
        if (!cmd.equals("RNTO")) {
            renameFrom = null;
            renameFromVirtual = null;
        }
        long rest = restOffset;
        if (!cmd.equals("REST")) {
            restOffset = 0;
        }

        // Befehle vor der Anmeldung
        switch (cmd) {
            case "USER":
                cmdUser(arg);
                return;
            case "PASS":
                cmdPass(arg);
                return;
            case "QUIT":
                reply(221, "Goodbye.");
                closed = true;
                return;
            case "NOOP":
                reply(200, "NOOP ok.");
                return;
            case "FEAT":
                cmdFeat();
                return;
            case "OPTS":
                cmdOpts(arg);
                return;
            case "SYST":
                reply(215, "UNIX Type: L8");
                return;
            case "HELP":
                cmdHelp();
                return;
            case "AUTH":
                reply(502, "TLS/SSL is not supported by this server.");
                return;
            case "PBSZ":
            case "PROT":
                reply(502, "TLS/SSL is not supported by this server.");
                return;
            default:
                break;
        }
        if (!loggedIn) {
            reply(530, "Please login with USER and PASS.");
            return;
        }

        switch (cmd) {
            case "PWD":
            case "XPWD":
                reply(257, quote(cwd) + " is the current directory");
                break;
            case "CWD":
            case "XCWD":
                cmdCwd(arg);
                break;
            case "CDUP":
            case "XCUP":
                cmdCwd("..");
                break;
            case "TYPE":
                cmdType(arg);
                break;
            case "MODE":
                if (arg.equalsIgnoreCase("S")) {
                    reply(200, "Mode set to S.");
                } else {
                    reply(504, "Only stream mode is supported.");
                }
                break;
            case "STRU":
                if (arg.equalsIgnoreCase("F")) {
                    reply(200, "Structure set to F.");
                } else {
                    reply(504, "Only file structure is supported.");
                }
                break;
            case "ALLO":
                reply(202, "ALLO is obsolete, no action needed.");
                break;
            case "ACCT":
                reply(202, "Account information not required.");
                break;
            case "SITE":
                reply(502, "SITE commands are not implemented.");
                break;
            case "PASV":
                cmdPasv();
                break;
            case "EPSV":
                cmdEpsv(arg);
                break;
            case "PORT":
                cmdPort(arg);
                break;
            case "EPRT":
                cmdEprt(arg);
                break;
            case "REST":
                cmdRest(arg);
                break;
            case "LIST":
                cmdList(arg, LIST_LONG);
                break;
            case "NLST":
                cmdList(arg, LIST_NAMES);
                break;
            case "MLSD":
                cmdList(arg, LIST_MLSD);
                break;
            case "MLST":
                cmdMlst(arg);
                break;
            case "STAT":
                if (arg.isEmpty()) {
                    sendStatus();
                } else {
                    cmdStatPath(arg);
                }
                break;
            case "RETR":
                cmdRetr(arg, rest);
                break;
            case "STOR":
                cmdStore(arg, rest, StoreMode.STOR);
                break;
            case "APPE":
                cmdStore(arg, rest, StoreMode.APPE);
                break;
            case "STOU":
                cmdStore(arg, rest, StoreMode.STOU);
                break;
            case "SIZE":
                cmdSize(arg);
                break;
            case "MDTM":
                cmdMdtm(arg);
                break;
            case "MFMT":
                cmdMfmt(arg);
                break;
            case "DELE":
                cmdDele(arg);
                break;
            case "RMD":
            case "XRMD":
                cmdRmd(arg);
                break;
            case "MKD":
            case "XMKD":
                cmdMkd(arg);
                break;
            case "RNFR":
                cmdRnfr(arg);
                break;
            case "RNTO":
                cmdRnto(arg, savedRename, savedRenameV);
                break;
            case "ABOR":
                reply(226, "No transfer in progress.");
                break;
            default:
                reply(500, "Unknown command.");
                break;
        }
    }

    private static String quote(String path) {
        return "\"" + path.replace("\"", "\"\"") + "\"";
    }

    // ------------------------------------------------------------ Anmeldung

    private void cmdUser(String arg) throws IOException {
        if (loggedIn) {
            reply(530, "Can't change user while logged in.");
            return;
        }
        if (arg.isEmpty()) {
            reply(501, "Syntax error in parameters or arguments.");
            return;
        }
        pendingUser = arg;
        if (cfg.anonymous) {
            reply(331, "Anonymous login ok, send any password.");
        } else {
            reply(331, "Password required.");
        }
    }

    private void cmdPass(String arg) throws IOException {
        if (loggedIn) {
            reply(503, "Already logged in.");
            return;
        }
        if (pendingUser == null) {
            reply(503, "Login with USER first.");
            return;
        }
        boolean ok;
        if (cfg.anonymous) {
            ok = true;
        } else {
            boolean u = constantTimeEquals(pendingUser, cfg.username);
            boolean p = constantTimeEquals(arg, cfg.password);
            ok = u && p;
        }
        if (ok) {
            loggedIn = true;
            loginFailures = 0;
            reply(230, "Login successful.");
            return;
        }
        pendingUser = null;
        loginFailures++;
        try {
            Thread.sleep(1000); // bremst Brute-Force-Versuche
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (loginFailures >= MAX_LOGIN_FAILURES) {
            reply(421, "Too many failed login attempts.");
            closed = true;
        } else {
            reply(530, "Login incorrect.");
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------ Information

    private void cmdFeat() throws IOException {
        List<String> f = new ArrayList<>(Arrays.asList(
                "UTF8", "MDTM", "MFMT", "SIZE", "REST STREAM",
                "MLST type*;size*;modify*;perm*;",
                "EPSV", "EPRT", "TVFS"));
        replyMulti(211, "Features:", f, "End");
    }

    private void cmdOpts(String arg) throws IOException {
        String up = arg.toUpperCase(Locale.ROOT);
        if (up.equals("UTF8 ON") || up.equals("UTF-8 ON")) {
            reply(200, "Always in UTF8 mode.");
        } else if (up.startsWith("UTF8") || up.startsWith("UTF-8")) {
            reply(501, "Only UTF8 mode is supported.");
        } else if (up.startsWith("MLST")) {
            String list = arg.length() > 4 ? arg.substring(4).trim() : "";
            Set<String> chosen = new LinkedHashSet<>();
            for (String fact : list.split(";")) {
                String f = fact.trim().toLowerCase(Locale.ROOT);
                if (f.equals("type") || f.equals("size") || f.equals("modify") || f.equals("perm")) {
                    chosen.add(f);
                }
            }
            mlstFacts = chosen;
            StringBuilder sb = new StringBuilder();
            for (String f : chosen) {
                sb.append(f).append(';');
            }
            reply(200, "MLST OPTS " + sb);
        } else {
            reply(501, "Option not understood.");
        }
    }

    private void cmdHelp() throws IOException {
        List<String> l = new ArrayList<>(Arrays.asList(
                "USER PASS QUIT NOOP SYST FEAT OPTS HELP STAT ABOR",
                "PWD CWD CDUP MKD RMD DELE RNFR RNTO SIZE MDTM MFMT",
                "TYPE MODE STRU PASV EPSV PORT EPRT REST",
                "LIST NLST MLSD MLST RETR STOR APPE STOU"));
        replyMulti(214, "The following commands are recognized:", l, "Help OK.");
    }

    private void sendStatus() throws IOException {
        List<String> l = new ArrayList<>();
        l.add("Connected to " + peer.getHostAddress());
        l.add("Logged in" + (loggedIn ? "" : " (not yet)"));
        l.add("TYPE: " + (binaryType ? "BINARY" : "ASCII") + ", STRUcture: File, Mode: Stream");
        Transfer t = transfer;
        l.add(t != null && t.isRunning() ? "Data transfer in progress" : "No data connection");
        replyMulti(211, "FTP server status:", l, "End of status");
    }

    private void cmdStatPath(String arg) throws IOException {
        String a = stripListFlags(arg);
        String vp = FtpFileSystem.resolveVirtual(cwd, a);
        File f = vp == null ? null : fs.resolveFollow(vp);
        if (f == null || !f.exists()) {
            reply(550, "No such file or directory.");
            return;
        }
        List<String> lines = new ArrayList<>();
        if (f.isDirectory()) {
            List<File> kids = fs.list(f);
            if (kids == null) {
                reply(550, "Cannot list directory.");
                return;
            }
            for (File k : kids) {
                lines.add(fs.listLine(k, k.getName(), cfg.readOnly));
            }
        } else {
            lines.add(fs.listLine(f, f.getName(), cfg.readOnly));
        }
        replyMulti(213, "Status of " + vp + ":", lines, "End of status");
    }

    // ------------------------------------------------------------ Verzeichnisse

    private void cmdCwd(String arg) throws IOException {
        if (arg.isEmpty()) {
            arg = "/"; // wie Apache FtpServer: CWD ohne Argument = Hauptverzeichnis
        }
        String vp = FtpFileSystem.resolveVirtual(cwd, arg);
        File f = vp == null ? null : fs.resolveFollow(vp);
        if (f == null || !f.isDirectory()) {
            reply(550, "Failed to change directory.");
            return;
        }
        cwd = vp;
        reply(250, "Directory successfully changed.");
    }

    private void cmdType(String arg) throws IOException {
        String a = arg.toUpperCase(Locale.ROOT).trim();
        if (a.equals("I") || a.equals("L 8") || a.equals("L8")) {
            binaryType = true;
            reply(200, "Switching to Binary mode.");
        } else if (a.equals("A") || a.equals("A N")) {
            // Bytes werden unverändert übertragen (wie vsftpd), damit keine Daten verfälscht werden.
            binaryType = false;
            reply(200, "Switching to ASCII mode.");
        } else {
            reply(504, "Type not supported.");
        }
    }

    private void cmdMkd(String arg) throws IOException {
        if (denyIfReadOnly()) {
            return;
        }
        if (arg.isEmpty()) {
            reply(501, "Syntax error in parameters or arguments.");
            return;
        }
        String vp = FtpFileSystem.resolveVirtual(cwd, arg);
        File f = vp == null || vp.equals("/") ? null : fs.resolveNoFollow(vp);
        if (f == null) {
            reply(550, "Create directory operation failed.");
            return;
        }
        try {
            Files.createDirectory(f.toPath());
            reply(257, quote(vp) + " created");
        } catch (FileAlreadyExistsException e) {
            reply(550, "Directory already exists.");
        } catch (IOException e) {
            reply(550, "Create directory operation failed.");
        }
    }

    private void cmdRmd(String arg) throws IOException {
        if (denyIfReadOnly()) {
            return;
        }
        String vp = FtpFileSystem.resolveVirtual(cwd, arg);
        File f = vp == null ? null : fs.resolveNoFollow(vp);
        if (arg.isEmpty() || f == null || fs.isRoot(f)) {
            reply(550, "Remove directory operation failed.");
            return;
        }
        Path p = f.toPath();
        if (!Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
            reply(550, Files.exists(p, LinkOption.NOFOLLOW_LINKS)
                    ? "Not a directory." : "No such directory.");
            return;
        }
        try {
            Files.delete(p); // löscht niemals rekursiv, nur leere Ordner
            server.fileChanged(f);
            if (cwd.equals(vp) || cwd.startsWith(vp + "/")) {
                cwd = "/";
            }
            reply(250, "Remove directory operation successful.");
        } catch (DirectoryNotEmptyException e) {
            reply(550, "Directory not empty.");
        } catch (IOException e) {
            reply(550, "Remove directory operation failed.");
        }
    }

    private void cmdDele(String arg) throws IOException {
        if (denyIfReadOnly()) {
            return;
        }
        String vp = FtpFileSystem.resolveVirtual(cwd, arg);
        File f = vp == null ? null : fs.resolveNoFollow(vp);
        if (arg.isEmpty() || f == null || fs.isRoot(f)) {
            reply(550, "Delete operation failed.");
            return;
        }
        Path p = f.toPath();
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
            reply(550, "No such file.");
            return;
        }
        if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
            reply(550, "Is a directory (use RMD).");
            return;
        }
        try {
            Files.delete(p); // genau diese eine Datei, keine Platzhalter
            server.fileChanged(f);
            reply(250, "Delete operation successful.");
        } catch (NoSuchFileException e) {
            reply(550, "No such file.");
        } catch (IOException e) {
            reply(550, "Delete operation failed.");
        }
    }

    private void cmdRnfr(String arg) throws IOException {
        if (denyIfReadOnly()) {
            return;
        }
        String vp = FtpFileSystem.resolveVirtual(cwd, arg);
        File f = vp == null ? null : fs.resolveNoFollow(vp);
        if (arg.isEmpty() || f == null || fs.isRoot(f)
                || !Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            reply(550, "RNFR command failed.");
            return;
        }
        renameFrom = f;
        renameFromVirtual = vp;
        reply(350, "Ready for RNTO.");
    }

    private void cmdRnto(String arg, File from, String fromV) throws IOException {
        if (denyIfReadOnly()) {
            return;
        }
        if (from == null) {
            reply(503, "RNFR required first.");
            return;
        }
        String vp = FtpFileSystem.resolveVirtual(cwd, arg);
        File to = vp == null ? null : fs.resolveNoFollow(vp);
        if (arg.isEmpty() || to == null || fs.isRoot(to)) {
            reply(553, "Rename failed: invalid target name.");
            return;
        }
        if (vp.equals(fromV)) {
            reply(250, "Rename successful.");
            return;
        }
        if (vp.startsWith(fromV + "/")) {
            reply(553, "Cannot move a directory into itself.");
            return;
        }
        Path src = from.toPath();
        Path dst = to.toPath();
        File parent = to.getParentFile();
        if (parent == null || !parent.isDirectory()) {
            reply(553, "Target directory does not exist.");
            return;
        }
        if (Files.exists(dst, LinkOption.NOFOLLOW_LINKS)) {
            // Nie stillschweigend eine vorhandene Datei überschreiben.
            reply(553, "Target already exists.");
            return;
        }
        try {
            Files.move(src, dst); // ohne REPLACE_EXISTING
            server.fileChanged(from);
            server.fileChanged(to);
            if (cwd.equals(fromV) || cwd.startsWith(fromV + "/")) {
                cwd = vp + cwd.substring(fromV.length());
            }
            reply(250, "Rename successful.");
        } catch (FileAlreadyExistsException e) {
            reply(553, "Target already exists.");
        } catch (IOException e) {
            reply(550, "Rename failed.");
        }
    }

    private boolean denyIfReadOnly() throws IOException {
        if (cfg.readOnly) {
            reply(550, "Permission denied (server is read-only).");
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------ Dateiinfos

    private void cmdSize(String arg) throws IOException {
        String vp = FtpFileSystem.resolveVirtual(cwd, arg);
        File f = arg.isEmpty() || vp == null ? null : fs.resolveFollow(vp);
        if (f == null || !f.isFile()) {
            reply(550, "Could not get file size.");
            return;
        }
        reply(213, Long.toString(f.length()));
    }

    private void cmdMdtm(String arg) throws IOException {
        String vp = FtpFileSystem.resolveVirtual(cwd, arg);
        File f = arg.isEmpty() || vp == null ? null : fs.resolveFollow(vp);
        if (f == null || !f.exists()) {
            reply(550, "Could not get file modification time.");
            return;
        }
        reply(213, FtpFileSystem.formatMlsxTime(f.lastModified()));
    }

    private void cmdMfmt(String arg) throws IOException {
        if (denyIfReadOnly()) {
            return;
        }
        int sp = arg.indexOf(' ');
        if (sp < 0) {
            reply(501, "Syntax error in parameters or arguments.");
            return;
        }
        long t = FtpFileSystem.parseMlsxTime(arg.substring(0, sp));
        String path = arg.substring(sp + 1);
        String vp = FtpFileSystem.resolveVirtual(cwd, path);
        File f = t < 0 || vp == null ? null : fs.resolveFollow(vp);
        if (t < 0) {
            reply(501, "Invalid time format.");
            return;
        }
        if (f == null || !f.exists() || !f.setLastModified(t)) {
            reply(550, "Could not set modification time.");
            return;
        }
        reply(213, "Modify=" + FtpFileSystem.formatMlsxTime(t) + "; " + path);
    }

    private void cmdRest(String arg) throws IOException {
        long n;
        try {
            n = Long.parseLong(arg.trim());
        } catch (NumberFormatException e) {
            n = -1;
        }
        if (n < 0) {
            reply(501, "Invalid REST parameter.");
            return;
        }
        restOffset = n;
        reply(350, "Restarting at " + n + ". Send STORE or RETRIEVE to initiate transfer.");
    }

    // ------------------------------------------------------------ Datenverbindung

    private void closeDataSetup() {
        ServerSocket ps = pasv;
        pasv = null;
        activeAddr = null;
        if (ps != null) {
            try {
                ps.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void cmdPasv() throws IOException {
        if (epsvAll) {
            reply(503, "EPSV ALL in effect, PASV not allowed.");
            return;
        }
        if (!(local instanceof Inet4Address)) {
            reply(501, "PASV is only available for IPv4, use EPSV.");
            return;
        }
        ServerSocket ss = openPassive();
        if (ss == null) {
            reply(425, "Can't open passive connection.");
            return;
        }
        int port = ss.getLocalPort();
        byte[] a = local.getAddress();
        reply(227, String.format(Locale.ROOT, "Entering Passive Mode (%d,%d,%d,%d,%d,%d).",
                a[0] & 255, a[1] & 255, a[2] & 255, a[3] & 255, port >> 8, port & 255));
    }

    private void cmdEpsv(String arg) throws IOException {
        String a = arg.trim();
        if (a.equalsIgnoreCase("ALL")) {
            epsvAll = true;
            reply(200, "EPSV ALL ok.");
            return;
        }
        if (!a.isEmpty()) {
            boolean v4 = local instanceof Inet4Address;
            if (!a.equals(v4 ? "1" : "2")) {
                reply(522, "Network protocol not supported, use (" + (v4 ? "1" : "2") + ")");
                return;
            }
        }
        ServerSocket ss = openPassive();
        if (ss == null) {
            reply(425, "Can't open passive connection.");
            return;
        }
        reply(229, "Entering Extended Passive Mode (|||" + ss.getLocalPort() + "|)");
    }

    private ServerSocket openPassive() {
        closeDataSetup();
        ServerSocket ss = null;
        try {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.setReceiveBufferSize(256 * 1024);
            ss.bind(new InetSocketAddress(local, 0), 1);
            pasv = ss;
            return ss;
        } catch (IOException e) {
            if (ss != null) {
                try {
                    ss.close();
                } catch (IOException ignored) {
                }
            }
            return null;
        }
    }

    private void cmdPort(String arg) throws IOException {
        if (epsvAll) {
            reply(503, "EPSV ALL in effect, PORT not allowed.");
            return;
        }
        String[] p = arg.trim().split(",");
        if (p.length != 6) {
            reply(501, "Illegal PORT command.");
            return;
        }
        try {
            int[] n = new int[6];
            for (int i = 0; i < 6; i++) {
                n[i] = Integer.parseInt(p[i].trim());
                if (n[i] < 0 || n[i] > 255) {
                    throw new NumberFormatException();
                }
            }
            InetAddress ip = InetAddress.getByAddress(
                    new byte[]{(byte) n[0], (byte) n[1], (byte) n[2], (byte) n[3]});
            setActive(ip, n[4] * 256 + n[5], 200, "PORT command successful.");
        } catch (NumberFormatException e) {
            reply(501, "Illegal PORT command.");
        }
    }

    private void cmdEprt(String arg) throws IOException {
        if (epsvAll) {
            reply(503, "EPSV ALL in effect, EPRT not allowed.");
            return;
        }
        if (arg.length() < 5) {
            reply(501, "Illegal EPRT command.");
            return;
        }
        char d = arg.charAt(0);
        String[] p = arg.split(java.util.regex.Pattern.quote(String.valueOf(d)), -1);
        // "|1|1.2.3.4|5000|" -> ["", "1", "1.2.3.4", "5000", ""]
        if (p.length < 4) {
            reply(501, "Illegal EPRT command.");
            return;
        }
        try {
            String proto = p[1];
            if (!proto.equals("1") && !proto.equals("2")) {
                reply(522, "Network protocol not supported, use (1,2)");
                return;
            }
            // Nur literale IP-Adressen akzeptieren (kein DNS-Lookup).
            if (!p[2].matches("[0-9a-fA-F:.]+")) {
                reply(501, "Illegal EPRT command.");
                return;
            }
            InetAddress ip = InetAddress.getByName(p[2]);
            int port = Integer.parseInt(p[3]);
            setActive(ip, port, 200, "EPRT command successful.");
        } catch (NumberFormatException | java.net.UnknownHostException e) {
            reply(501, "Illegal EPRT command.");
        }
    }

    private void setActive(InetAddress ip, int port, int okCode, String okText) throws IOException {
        // Schutz vor FTP-Bounce: Daten nur an den Client, der auch die Steuerverbindung hält.
        if (!ip.equals(peer) || port < 1024 || port > 65535) {
            reply(501, "Illegal address or port (must match the client, port >= 1024).");
            return;
        }
        closeDataSetup();
        activeAddr = new InetSocketAddress(ip, port);
        reply(okCode, okText);
    }

    private boolean hasDataSetup() {
        return pasv != null || activeAddr != null;
    }

    private static final class DataConnectException extends IOException {
        DataConnectException(String m) {
            super(m);
        }
    }

    /** Fehler beim lokalen Lesen/Schreiben (Dateisystem), nicht im Netzwerk. */
    private static final class LocalIOException extends IOException {
        LocalIOException(IOException cause) {
            super(cause.getMessage(), cause);
        }
    }

    private static final class AbortedException extends IOException {
        AbortedException() {
            super("aborted");
        }
    }

    // ------------------------------------------------------------ Übertragungen

    private interface TransferTask {
        /** Führt die Übertragung aus. Bei Erfolg muss alles abgeschlossen sein (z. B. Rename). */
        void run(Socket data, Transfer t) throws IOException;

        /** Räumt immer auf (Streams, Temp-Dateien, Sperren); mehrfach aufrufbar. */
        void cleanup();
    }

    private final class Transfer implements Runnable {
        private final ServerSocket pasvSock;
        private final InetSocketAddress active;
        private final TransferTask task;
        private final Thread thread;
        private final CountDownLatch done = new CountDownLatch(1);
        private volatile boolean aborted;
        private volatile Socket data;

        Transfer(ServerSocket pasvSock, InetSocketAddress active, TransferTask task) {
            this.pasvSock = pasvSock;
            this.active = active;
            this.task = task;
            this.thread = new Thread(this, "ftp-transfer");
            this.thread.setDaemon(true);
        }

        void start() {
            thread.start();
        }

        boolean isRunning() {
            return done.getCount() > 0;
        }

        void checkAborted() throws IOException {
            if (aborted) {
                throw new AbortedException();
            }
        }

        void abort() {
            aborted = true;
            FtpServer.closeQuietly(data);
            if (pasvSock != null) {
                try {
                    pasvSock.close();
                } catch (IOException ignored) {
                }
            }
        }

        boolean awaitDone(long millis) {
            try {
                if (millis == Long.MAX_VALUE) {
                    done.await();
                    return true;
                }
                return done.await(millis, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        @Override
        public void run() {
            try {
                Socket s = openData();
                data = s;
                checkAborted();
                task.run(s, this);
                FtpServer.closeQuietly(s);
                data = null;
                replyQuiet(226, "Transfer complete.");
            } catch (AbortedException e) {
                replyQuiet(426, "Connection closed; transfer aborted.");
            } catch (DataConnectException e) {
                server.log("Datenverbindung fehlgeschlagen: " + e.getMessage());
                if (aborted) {
                    replyQuiet(426, "Connection closed; transfer aborted.");
                } else {
                    replyQuiet(425, "Can't open data connection.");
                }
            } catch (LocalIOException e) {
                server.log("Lokaler Dateifehler: " + e);
                String m = String.valueOf(e.getMessage());
                if (m.contains("ENOSPC") || m.contains("No space left")) {
                    replyQuiet(552, "Requested file action aborted: no space left on device.");
                } else {
                    replyQuiet(451, "Requested action aborted: local error in processing.");
                }
            } catch (IOException e) {
                server.log("Übertragung abgebrochen: " + e);
                replyQuiet(426, "Connection closed; transfer aborted.");
            } catch (RuntimeException e) {
                server.log("Fehler in Übertragung: " + e);
                replyQuiet(451, "Requested action aborted: local error in processing.");
            } finally {
                FtpServer.closeQuietly(data);
                try {
                    task.cleanup();
                } catch (RuntimeException ignored) {
                }
                lastActivity = System.currentTimeMillis();
                done.countDown();
                server.transferEnded();
            }
        }

        private Socket openData() throws IOException {
            Socket s;
            if (pasvSock != null) {
                long deadline = System.currentTimeMillis() + CONNECT_TIMEOUT_MS;
                try {
                    while (true) {
                        int left = (int) (deadline - System.currentTimeMillis());
                        if (left <= 0) {
                            throw new DataConnectException("accept timeout");
                        }
                        pasvSock.setSoTimeout(left);
                        Socket c = pasvSock.accept();
                        if (peer.equals(normalize(c.getInetAddress()))) {
                            s = c;
                            break;
                        }
                        FtpServer.closeQuietly(c); // Fremde Verbindung abweisen
                    }
                } catch (SocketTimeoutException e) {
                    throw new DataConnectException("accept timeout");
                } catch (IOException e) {
                    throw e instanceof DataConnectException ? e : new DataConnectException(e.toString());
                } finally {
                    try {
                        pasvSock.close();
                    } catch (IOException ignored) {
                    }
                }
            } else {
                s = new Socket();
                try {
                    s.bind(new InetSocketAddress(local, 0));
                    s.connect(active, CONNECT_TIMEOUT_MS);
                } catch (IOException e) {
                    FtpServer.closeQuietly(s);
                    throw new DataConnectException(e.toString());
                }
            }
            try {
                s.setSoTimeout(DATA_TIMEOUT_MS);
                s.setKeepAlive(true);
                s.setSendBufferSize(256 * 1024);
                s.setReceiveBufferSize(256 * 1024);
            } catch (IOException e) {
                FtpServer.closeQuietly(s);
                throw new DataConnectException(e.toString());
            }
            return s;
        }
    }

    /**
     * Prüft, ob PASV/PORT vorbereitet wurde, antwortet sonst mit 425. Muss vor der 150-Antwort
     * aufgerufen werden.
     */
    private boolean requireDataSetup() throws IOException {
        if (!hasDataSetup()) {
            reply(425, "Use PORT, PASV or EPSV first.");
            return false;
        }
        return true;
    }

    private void startTransfer(int code, String text, TransferTask task) throws IOException {
        ServerSocket ps = pasv;
        InetSocketAddress ac = activeAddr;
        pasv = null;
        activeAddr = null;
        Transfer t = new Transfer(ps, ac, task);
        transfer = t;
        reply(code, text); // 150 muss vor einem möglichen 226 beim Client ankommen
        server.transferStarted();
        t.start();
    }

    // ---- LIST / NLST / MLSD

    private static final int LIST_LONG = 0;
    private static final int LIST_NAMES = 1;
    private static final int LIST_MLSD = 2;

    private static String stripListFlags(String arg) {
        String a = arg;
        while (a.startsWith("-")) {
            int sp = a.indexOf(' ');
            if (sp < 0) {
                return "";
            }
            a = a.substring(sp + 1);
            while (a.startsWith(" ")) {
                a = a.substring(1);
            }
        }
        return a;
    }

    private void cmdList(String arg, final int mode) throws IOException {
        String a = mode == LIST_MLSD ? arg : stripListFlags(arg);
        String vp = FtpFileSystem.resolveVirtual(cwd, a);
        File f = vp == null ? null : fs.resolveFollow(vp);
        if (f == null || !f.exists()) {
            reply(550, "No such file or directory.");
            return;
        }
        if (mode == LIST_MLSD && !f.isDirectory()) {
            reply(501, "Not a directory.");
            return;
        }
        final List<File> entries;
        final boolean single = !f.isDirectory();
        if (single) {
            entries = new ArrayList<>(1);
            entries.add(f);
        } else {
            entries = fs.list(f);
            if (entries == null) {
                reply(550, "Cannot list directory.");
                return;
            }
        }
        if (!requireDataSetup()) {
            return;
        }
        final String nlstSingleName = a.isEmpty() ? f.getName() : a;
        startTransfer(150, "Here comes the directory listing.", new TransferTask() {
            @Override
            public void run(Socket data, Transfer t) throws IOException {
                BufferedWriter w = new BufferedWriter(
                        new OutputStreamWriter(data.getOutputStream(), StandardCharsets.UTF_8),
                        BUF_SIZE);
                int count = 0;
                for (File e : entries) {
                    String line;
                    String name = e.getName();
                    if (mode == LIST_LONG) {
                        line = fs.listLine(e, name, cfg.readOnly);
                    } else if (mode == LIST_NAMES) {
                        line = single ? nlstSingleName : name;
                    } else {
                        line = fs.mlsxLine(e, name, mlstFacts, cfg.readOnly);
                    }
                    w.write(line);
                    w.write("\r\n");
                    if ((++count & 0xFF) == 0) {
                        t.checkAborted();
                    }
                }
                w.flush();
            }

            @Override
            public void cleanup() {
            }
        });
    }

    private void cmdMlst(String arg) throws IOException {
        String vp = FtpFileSystem.resolveVirtual(cwd, arg);
        File f = vp == null ? null : fs.resolveFollow(vp);
        if (f == null || !f.exists()) {
            reply(550, "No such file or directory.");
            return;
        }
        List<String> l = new ArrayList<>(1);
        l.add(fs.mlsxLine(f, vp, mlstFacts, cfg.readOnly));
        replyMulti(250, "Listing " + vp, l, "End");
    }

    // ---- RETR

    private void cmdRetr(String arg, final long offset) throws IOException {
        String vp = FtpFileSystem.resolveVirtual(cwd, arg);
        File f = arg.isEmpty() || vp == null ? null : fs.resolveFollow(vp);
        if (f == null || !f.isFile()) {
            reply(550, "Failed to open file.");
            return;
        }
        if (offset > f.length()) {
            reply(554, "Invalid REST parameter.");
            return;
        }
        if (!requireDataSetup()) {
            return;
        }
        final FileInputStream fis;
        try {
            fis = new FileInputStream(f);
        } catch (IOException e) {
            reply(550, "Failed to open file.");
            return;
        }
        final long size = f.length();
        startTransfer(150, "Opening BINARY mode data connection for " + f.getName()
                + " (" + size + " bytes).", new TransferTask() {
            @Override
            public void run(Socket data, Transfer t) throws IOException {
                OutputStream os = data.getOutputStream();
                try {
                    if (offset > 0) {
                        fis.getChannel().position(offset);
                    }
                } catch (IOException e) {
                    throw new LocalIOException(e);
                }
                byte[] buf = new byte[BUF_SIZE];
                while (true) {
                    int n;
                    try {
                        n = fis.read(buf);
                    } catch (IOException e) {
                        throw new LocalIOException(e);
                    }
                    if (n < 0) {
                        break;
                    }
                    os.write(buf, 0, n);
                    t.checkAborted();
                }
                os.flush();
            }

            @Override
            public void cleanup() {
                try {
                    fis.close();
                } catch (IOException ignored) {
                }
            }
        });
    }

    // ---- STOR / APPE / STOU

    private enum StoreMode {STOR, APPE, STOU}

    private void cmdStore(String arg, long rest, StoreMode mode) throws IOException {
        if (denyIfReadOnly()) {
            return;
        }
        String vp;
        if (mode == StoreMode.STOU) {
            vp = FtpFileSystem.resolveVirtual(cwd, "stou-" + Long.toHexString(RANDOM.nextLong() & Long.MAX_VALUE));
        } else {
            if (arg.isEmpty()) {
                reply(501, "Syntax error in parameters or arguments.");
                return;
            }
            vp = FtpFileSystem.resolveVirtual(cwd, arg);
        }
        File target = vp == null || vp.equals("/") ? null : fs.resolveFollow(vp);
        if (target == null) {
            reply(553, "Could not create file.");
            return;
        }
        File parent = target.getParentFile();
        if (parent == null || !parent.isDirectory()) {
            reply(550, "Target directory does not exist.");
            return;
        }
        if (target.isDirectory()) {
            reply(550, "Target is a directory.");
            return;
        }
        if (mode == StoreMode.STOU && target.exists()) {
            reply(550, "Could not create unique file.");
            return;
        }
        if (mode == StoreMode.STOR && rest > 0) {
            if (!target.isFile() || rest > target.length()) {
                reply(554, "Invalid REST parameter.");
                return;
            }
        }
        if (!requireDataSetup()) {
            return;
        }
        final String lockKey = target.getPath();
        if (!server.tryLockUpload(lockKey)) {
            reply(550, "File is currently being written by another transfer.");
            return;
        }
        // Ab hier muss der Lock bei jedem Fehler wieder freigegeben werden.
        RandomAccessFile raf = null;
        File tmp = null;
        boolean started = false;
        try {
            long startPos;
            if (mode == StoreMode.APPE) {
                raf = new RandomAccessFile(target, "rw");
                startPos = raf.length();
            } else if (mode == StoreMode.STOR && rest > 0) {
                raf = new RandomAccessFile(target, "rw");
                startPos = rest;
            } else {
                // Normaler Upload: in Temp-Datei schreiben, erst nach vollständigem Empfang
                // atomar an die Stelle der Zieldatei verschieben. Abbruch lässt Original intakt.
                tmp = new File(parent, FtpFileSystem.TMP_PREFIX
                        + Long.toHexString(RANDOM.nextLong() & Long.MAX_VALUE) + ".tmp");
                raf = new RandomAccessFile(tmp, "rw");
                startPos = 0;
            }
            raf.seek(startPos);
            if (tmp != null) {
                fs.hideTemp(tmp);
            }
            final StoreTask task = new StoreTask(raf, tmp, target, lockKey);
            String msg = mode == StoreMode.STOU ? "FILE: " + target.getName()
                    : "Ok to send data.";
            startTransfer(150, msg, task);
            started = true;
        } catch (IOException e) {
            reply(553, "Could not create file.");
        } finally {
            if (!started) {
                if (raf != null) {
                    try {
                        raf.close();
                    } catch (IOException ignored) {
                    }
                }
                if (tmp != null) {
                    fs.unhideTemp(tmp);
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
                server.unlockUpload(lockKey);
            }
        }
    }

    private final class StoreTask implements TransferTask {
        private final RandomAccessFile raf;
        private final File tmp;
        private final File target;
        private final String lockKey;
        private boolean cleaned;

        StoreTask(RandomAccessFile raf, File tmp, File target, String lockKey) {
            this.raf = raf;
            this.tmp = tmp;
            this.target = target;
            this.lockKey = lockKey;
        }

        @Override
        public void run(Socket data, Transfer t) throws IOException {
            InputStream is = data.getInputStream();
            byte[] buf = new byte[BUF_SIZE];
            while (true) {
                int n = is.read(buf); // Netzwerkfehler bzw. Timeout -> Abbruch (426)
                if (n < 0) {
                    break;
                }
                try {
                    raf.write(buf, 0, n);
                } catch (IOException e) {
                    throw new LocalIOException(e);
                }
                t.checkAborted();
            }
            t.checkAborted();
            try {
                raf.getFD().sync(); // Daten sicher auf den Speicher, bevor 226 gesendet wird
                raf.close();
                if (tmp != null) {
                    moveIntoPlace();
                }
                server.fileChanged(target); // Medienbibliothek (Galerie usw.) aktualisieren
            } catch (IOException e) {
                throw new LocalIOException(e);
            }
        }

        private void moveIntoPlace() throws IOException {
            Path src = tmp.toPath();
            Path dst = target.toPath();
            try {
                Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
            }
        }

        @Override
        public synchronized void cleanup() {
            if (cleaned) {
                return;
            }
            cleaned = true;
            try {
                raf.close();
            } catch (IOException ignored) {
            }
            if (tmp != null) {
                fs.unhideTemp(tmp);
                //noinspection ResultOfMethodCallIgnored
                tmp.delete(); // existiert nach erfolgreichem Verschieben nicht mehr
            } else {
                server.fileChanged(target); // APPE/REST: auch bei Abbruch wurde die Datei verändert
            }
            server.unlockUpload(lockKey);
        }
    }
}
