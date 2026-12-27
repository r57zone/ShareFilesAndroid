package com.r57zone.sharefiles.ftp;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Eigenständiger FTP-Server (RFC 959, 2389, 2428, 3659, 2640 UTF-8). Reines Java, keine
 * Android-Abhängigkeiten.
 */
public final class FtpServer {

    public interface Listener {
        /** Der Server wurde unerwartet beendet (z. B. Accept-Schleife ausgefallen). */
        void onFatalError(Throwable t);
    }

    /** Wird gemeldet, sobald mindestens eine Datenübertragung läuft bzw. keine mehr läuft. */
    public interface ActivityListener {
        void onTransfersActive(boolean active);
    }

    /** Wird gemeldet, wenn eine Datei oder ein Ordner angelegt, geändert, umbenannt oder gelöscht wurde. */
    public interface FileListener {
        void onFileChanged(File file);
    }

    public interface Logger {
        void log(String line);
    }

    public static final class Config {
        public final File root;
        public final int port;
        public final boolean anonymous;
        public final String username;
        public final String password;
        public final boolean readOnly;

        public Config(File root, int port, boolean anonymous, String username, String password,
                      boolean readOnly) {
            if (root == null) {
                throw new IllegalArgumentException("root");
            }
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("port");
            }
            if (!anonymous && (username == null || username.isEmpty() || password == null)) {
                throw new IllegalArgumentException("Benutzername/Passwort fehlen");
            }
            this.root = root;
            this.port = port;
            this.anonymous = anonymous;
            this.username = username == null ? "" : username;
            this.password = password == null ? "" : password;
            this.readOnly = readOnly;
        }
    }

    static final int MAX_SESSIONS = 32;

    private final Config config;
    private final Listener listener;
    private volatile Logger logger;
    private volatile ActivityListener activityListener;
    private volatile FileListener fileListener;
    private int activeTransfers;

    private final Set<FtpSession> sessions = ConcurrentHashMap.newKeySet();
    private final Set<String> activeUploads = ConcurrentHashMap.newKeySet();

    private ServerSocket serverSocket;
    private ExecutorService pool;
    private Thread acceptThread;
    private FtpFileSystem fs;
    private volatile boolean running;

    public FtpServer(Config config, Listener listener) {
        this.config = config;
        this.listener = listener;
    }

    public void setActivityListener(ActivityListener l) {
        this.activityListener = l;
    }

    synchronized void transferStarted() {
        if (activeTransfers++ == 0 && activityListener != null) {
            activityListener.onTransfersActive(true);
        }
    }

    synchronized void transferEnded() {
        if (--activeTransfers == 0 && activityListener != null) {
            activityListener.onTransfersActive(false);
        }
    }

    public void setFileListener(FileListener l) {
        this.fileListener = l;
    }

    void fileChanged(File f) {
        FileListener l = fileListener;
        if (l != null && f != null) {
            try {
                l.onFileChanged(f);
            } catch (RuntimeException ignored) {
            }
        }
    }

    public void setLogger(Logger logger) {
        this.logger = logger;
    }

    public boolean isRunning() {
        return running;
    }

    /** Port, auf dem der Server tatsächlich lauscht (nützlich bei Port 0 in Tests). */
    public synchronized int getPort() {
        return serverSocket == null ? -1 : serverSocket.getLocalPort();
    }

    public synchronized void start() throws IOException {
        if (running) {
            throw new IllegalStateException("läuft bereits");
        }
        fs = new FtpFileSystem(config.root);
        if (!fs.root().canRead()) {
            throw new IOException("Ordner nicht lesbar: " + config.root);
        }
        ServerSocket ss = new ServerSocket();
        try {
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(config.port), 64);
        } catch (IOException e) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
        serverSocket = ss;
        pool = Executors.newCachedThreadPool(new ThreadFactory() {
            private final AtomicInteger n = new AtomicInteger();

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ftp-session-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            }
        });
        running = true;
        acceptThread = new Thread(this::acceptLoop, "ftp-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        log("Server gestartet auf Port " + ss.getLocalPort() + ", Wurzel " + fs.root());
    }

    public void stop() {
        ExecutorService p;
        ServerSocket ss;
        Thread at;
        synchronized (this) {
            if (!running) {
                return;
            }
            running = false;
            p = pool;
            ss = serverSocket;
            at = acceptThread;
            pool = null;
            serverSocket = null;
            acceptThread = null;
        }
        try {
            ss.close();
        } catch (IOException ignored) {
        }
        for (FtpSession s : sessions.toArray(new FtpSession[0])) {
            s.close();
        }
        p.shutdownNow();
        try {
            if (at != Thread.currentThread()) {
                at.join(2000);
            }
            p.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        log("Server gestoppt");
    }

    private void acceptLoop() {
        ServerSocket ss;
        ExecutorService p;
        synchronized (this) {
            ss = serverSocket;
            p = pool;
        }
        int consecutiveErrors = 0;
        while (running) {
            Socket s;
            try {
                s = ss.accept();
                consecutiveErrors = 0;
            } catch (IOException e) {
                if (!running) {
                    return;
                }
                if (ss.isClosed() || ++consecutiveErrors > 50) {
                    fatal(e);
                    return;
                }
                try {
                    Thread.sleep(100);
                } catch (InterruptedException ie) {
                    return;
                }
                continue;
            }
            try {
                if (sessions.size() >= MAX_SESSIONS) {
                    try {
                        s.getOutputStream().write("421 Too many connections.\r\n"
                                .getBytes(StandardCharsets.US_ASCII));
                    } catch (IOException ignored) {
                    }
                    closeQuietly(s);
                    continue;
                }
                FtpSession session = new FtpSession(this, config, fs, s);
                sessions.add(session);
                p.execute(session);
            } catch (RuntimeException e) {
                // z. B. RejectedExecutionException beim Beenden
                closeQuietly(s);
            }
        }
    }

    private void fatal(Throwable t) {
        log("Fataler Fehler: " + t);
        boolean notify;
        synchronized (this) {
            notify = running;
        }
        if (notify) {
            stop();
            if (listener != null) {
                listener.onFatalError(t);
            }
        }
    }

    // ------------------------------------------------------- Hilfen für Sessions

    void sessionEnded(FtpSession s) {
        sessions.remove(s);
    }

    /** Verhindert zwei gleichzeitige Uploads auf dieselbe Datei. */
    boolean tryLockUpload(String path) {
        return activeUploads.add(path);
    }

    void unlockUpload(String path) {
        activeUploads.remove(path);
    }

    void log(String line) {
        Logger l = logger;
        if (l != null) {
            l.log(line);
        }
    }

    static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }
}
