package app.photoshare;

import java.io.BufferedInputStream;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

final class CameraFtp implements Closeable {
    interface Storage {
        Upload begin() throws IOException;
    }

    interface Upload extends Closeable {
        void save(String filename, InputStream input, long expectedBytes) throws IOException;
        @Override void close();
    }

    private final Inet4Address host;
    private final String username;
    private final byte[] password;
    private final Storage storage;
    private final IntConsumer connected;
    private final ServerSocket control;
    private final Set<Connection> clients = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 6, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>());

    CameraFtp(Inet4Address host, int port, String username, String password, Storage storage, IntConsumer connected)
            throws IOException {
        this.host = host;
        this.username = username;
        this.password = password.getBytes(StandardCharsets.UTF_8);
        this.storage = storage;
        this.connected = connected;
        control = bind(port);
        Thread receiver = new Thread(this::accept, "PhotoShare FTP listener");
        receiver.setDaemon(true);
        receiver.start();
    }

    int port() { return control.getLocalPort(); }

    private ServerSocket bind(int port) throws IOException {
        ServerSocket socket = new ServerSocket();
        try {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(host, port), 8);
            return socket;
        } catch (IOException failure) {
            closeQuietly(socket);
            throw failure;
        }
    }

    private void accept() {
        while (!control.isClosed()) {
            try {
                Connection client = new Connection(control.accept());
                clients.add(client);
                try {
                    workers.execute(client);
                } catch (RejectedExecutionException busy) {
                    clients.remove(client);
                    client.close();
                }
            } catch (IOException failure) {
                close();
            }
        }
    }

    @Override public void close() {
        closeQuietly(control);
        workers.shutdownNow();
        for (Connection client : clients) client.close();
    }

    private final class Connection implements Runnable, Closeable {
        private final Socket socket;
        private BufferedWriter reply;
        private volatile ServerSocket passive;
        private volatile Socket data;
        private InetSocketAddress active;
        private boolean named;
        private boolean loggedIn;
        private int failures;
        private long expected = -1;

        Connection(Socket socket) { this.socket = socket; }

        @Override public void run() {
            try {
                socket.setSoTimeout(30 * 60 * 1000);
                InputStream commands = new BufferedInputStream(socket.getInputStream());
                reply = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
                send("220 PhotoShare Camera FTP ready");
                String line;
                while ((line = readLine(commands)) != null && command(line)) {
                    // Read the next command on the control connection.
                }
            } catch (IOException ignored) {
                // Disconnects and timeouts end only this camera session.
            } finally {
                close();
                clients.remove(this);
                setLoggedIn(false);
            }
        }

        private boolean command(String line) throws IOException {
            int separator = line.indexOf(' ');
            String operation = (separator < 0 ? line : line.substring(0, separator)).toUpperCase(Locale.ROOT);
            String argument = separator < 0 ? "" : line.substring(separator + 1);
            switch (operation) {
                case "QUIT" -> { send("221 Goodbye"); return false; }
                case "USER" -> {
                    setLoggedIn(false);
                    named = username.equals(argument);
                    closeData();
                    send("331 Password required");
                }
                case "PASS" -> {
                    boolean match = MessageDigest.isEqual(password, argument.getBytes(StandardCharsets.UTF_8));
                    if (named && match) {
                        setLoggedIn(true);
                        failures = 0;
                        send("230 Logged in");
                    } else {
                        setLoggedIn(false);
                        send("530 Login incorrect");
                        if (++failures >= 3) return false;
                    }
                }
                case "FEAT" -> send("211-Features\r\n UTF8\r\n EPSV\r\n211 End");
                case "OPTS" -> send("UTF8 ON".equalsIgnoreCase(argument) ? "200 UTF8 enabled" : "501 Unsupported option");
                case "SYST" -> send("215 UNIX Type: L8");
                case "NOOP" -> send("200 OK");
                default -> {
                    if (!loggedIn) send("530 Please log in");
                    else authenticated(operation, argument);
                }
            }
            return true;
        }

        private void authenticated(String operation, String argument) throws IOException {
            switch (operation) {
                case "PWD", "XPWD" -> send("257 \"/\" is the album folder");
                case "CWD", "XCWD" -> send(argument.equals("/") || argument.equals(".") ? "250 Directory changed" : "550 Use the album root / only");
                case "CDUP", "XCUP" -> send("250 Already at the album root");
                case "TYPE" -> send(argument.matches("(?i)[AI]( N)?|L 8") ? "200 Type set" : "504 Unsupported type");
                case "MODE" -> send("S".equalsIgnoreCase(argument) ? "200 Stream mode" : "504 Unsupported mode");
                case "STRU" -> send("F".equalsIgnoreCase(argument) ? "200 File structure" : "504 Unsupported structure");
                case "PASV", "EPSV" -> openPassive(operation.equals("EPSV"), argument);
                case "PORT", "EPRT" -> setActive(operation, argument);
                case "ALLO" -> allocate(argument);
                case "STOR" -> store(argument);
                case "LIST", "NLST", "MLSD" -> transfer(null, -1);
                case "ABOR" -> { closeData(); expected = -1; send("226 No transfer active"); }
                case "SIZE", "MDTM", "RETR", "DELE", "MKD", "RNFR", "RNTO", "REST" -> send("550 The camera account can only upload photos");
                default -> send("502 Command not implemented");
            }
        }

        private void openPassive(boolean extended, String argument) throws IOException {
            closeData();
            if (extended && "ALL".equalsIgnoreCase(argument)) {
                send("200 Use EPSV for data connections");
                return;
            }
            if (extended && !argument.isEmpty() && !argument.equals("1")) {
                send("522 Network protocol not supported, use (1)");
                return;
            }
            try {
                passive = bind(0);
                if (socket.isClosed()) { closeData(); return; }
                int port = passive.getLocalPort();
                if (extended) send("229 Entering Extended Passive Mode (|||" + port + "|)");
                else send("227 Entering Passive Mode (" + host.getHostAddress().replace('.', ',')
                        + "," + (port / 256) + "," + (port % 256) + ")");
            } catch (IOException failure) {
                closeData();
                send("425 Could not enter passive mode");
            }
        }

        private void setActive(String operation, String argument) throws IOException {
            closeData();
            try {
                String ip;
                int port;
                if (operation.equals("PORT")) {
                    String[] fields = argument.split(",", -1);
                    if (fields.length != 6) throw new IllegalArgumentException();
                    ip = byteField(fields[0]) + "." + byteField(fields[1]) + "." + byteField(fields[2]) + "." + byteField(fields[3]);
                    port = byteField(fields[4]) * 256 + byteField(fields[5]);
                } else {
                    if (argument.isEmpty()) throw new IllegalArgumentException();
                    String[] fields = argument.split(java.util.regex.Pattern.quote(argument.substring(0, 1)), -1);
                    if (fields.length != 5 || !fields[1].equals("1") || !fields[4].isEmpty()) throw new IllegalArgumentException();
                    ip = fields[2];
                    port = Integer.parseInt(fields[3]);
                }
                InetAddress peer = socket.getInetAddress();
                if (!peer.getHostAddress().equals(ip) || port < 1024 || port > 65535) throw new IllegalArgumentException();
                active = new InetSocketAddress(peer, port);
                send("200 Data address accepted");
            } catch (IllegalArgumentException invalid) {
                send("501 Invalid data address");
            }
        }

        private void allocate(String argument) throws IOException {
            try {
                expected = Long.parseLong(argument.split(" ", 2)[0]);
                if (expected < 0) throw new NumberFormatException();
                send("200 Upload size accepted");
            } catch (NumberFormatException invalid) {
                expected = -1;
                send("501 Invalid upload size");
            }
        }

        private void store(String argument) throws IOException {
            String filename = argument.startsWith("/") ? argument.substring(1) : argument;
            long bytes = expected;
            expected = -1;
            if (!PhotoNames.validUpload(filename)) {
                closeData();
                send("553 Send a supported photo filename to the album root");
                return;
            }
            transfer(filename, bytes);
        }

        private void transfer(String filename, long bytes) throws IOException {
            if (active == null && passive == null) {
                send("425 Set up a data connection first");
                return;
            }
            try (Upload upload = filename == null ? null : storage.begin()) {
                send("150 Opening data connection");
                try (Socket connection = connectData()) {
                    if (upload != null) upload.save(filename, connection.getInputStream(), bytes);
                }
            } catch (IOException | RuntimeException failed) {
                send("451 Transfer failed or album folder unavailable");
                return;
            } finally {
                closeData();
            }
            send("226 Transfer complete");
        }

        private Socket connectData() throws IOException {
            ServerSocket waiting = passive;
            if (waiting != null) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while (true) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) throw new IOException("Passive connection timed out");
                    waiting.setSoTimeout((int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
                    Socket incoming = waiting.accept();
                    if (socket.getInetAddress().equals(incoming.getInetAddress())) {
                        data = incoming;
                        break;
                    }
                    closeQuietly(incoming);
                }
            } else {
                data = new Socket();
                if (socket.isClosed()) throw new IOException("Camera disconnected");
                data.bind(new InetSocketAddress(host, 0));
                data.connect(active, 15_000);
            }
            Socket connected = data;
            if (connected == null || socket.isClosed()) throw new IOException("Camera disconnected");
            connected.setSoTimeout(45_000);
            return connected;
        }

        private void setLoggedIn(boolean value) {
            if (loggedIn == value) return;
            loggedIn = value;
            connected.accept(value ? 1 : -1);
        }

        private void send(String message) throws IOException {
            reply.write(message);
            reply.write("\r\n");
            reply.flush();
        }

        private void closeData() {
            closeQuietly(passive);
            closeQuietly(data);
            passive = null;
            data = null;
            active = null;
        }

        @Override public void close() {
            closeQuietly(socket);
            closeData();
        }
    }

    private static String readLine(InputStream input) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(100);
        for (int value; (value = input.read()) != -1; ) {
            if (value == '\n') return new String(line.toByteArray(), StandardCharsets.UTF_8);
            if (value == '\r') continue;
            if (line.size() >= 2048) throw new IOException("FTP command too long");
            line.write(value);
        }
        return null;
    }

    private static int byteField(String field) {
        int value = Integer.parseInt(field);
        if (value < 0 || value > 255) throw new IllegalArgumentException();
        return value;
    }

    private static void closeQuietly(Closeable resource) {
        if (resource == null) return;
        try { resource.close(); }
        catch (IOException ignored) { /* The connection is already ending. */ }
    }
}
