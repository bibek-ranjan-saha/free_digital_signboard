package org.freedigitalsignboard;

import org.json.JSONException;
import org.json.JSONObject;

import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

final class EditServer implements AutoCloseable {
    static final int PORT = 8443;
    static final long WINDOW_MS = 20 * 60 * 1000L;
    private static final String CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final Set<String> TLS = Set.of("TLSv1.2", "TLSv1.3");
    private static final Set<String> CIPHERS = Set.of(
            "TLS_AES_128_GCM_SHA256", "TLS_AES_256_GCM_SHA384", "TLS_CHACHA20_POLY1305_SHA256",
            "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256", "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384",
            "TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256");
    private static final Map<String, String> STATIC_TYPES = Map.of(
            "/", "text/html; charset=utf-8",
            "/app.css", "text/css; charset=utf-8",
            "/app.js", "text/javascript; charset=utf-8");
    private static final int MAX_LINE = 4096;
    private static final int MAX_HEADERS = 16 * 1024;

    interface Dashboard {
        InputStream open(String filename) throws IOException;
    }

    private final SSLServerSocket listener;
    private final Set<SSLSocket> sockets = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            0, 6, 15, TimeUnit.SECONDS, new SynchronousQueue<>());
    private final ScheduledExecutorService timer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
    private final SecureRandom random = new SecureRandom();
    private final Inet4Address address;
    private final int prefix;
    private final String host;
    private final String code;
    private final long expires;
    private final LongSupplier monotonicMillis;
    private final PlaylistStore store;
    private final Dashboard dashboard;
    private final TlsIdentity identity;
    private volatile boolean stopped;
    private volatile String token;
    private int attempts;

    EditServer(Inet4Address address, int prefix, int port, PlaylistStore store, Dashboard dashboard,
               TlsIdentity identity, LongSupplier monotonicMillis) throws IOException {
        this.address = address;
        this.prefix = prefix;
        this.store = store;
        this.dashboard = dashboard;
        this.identity = identity;
        this.monotonicMillis = monotonicMillis;
        StringBuilder pairing = new StringBuilder();
        for (int i = 0; i < 12; i++) pairing.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
        code = pairing.toString();
        SSLServerSocket socket = (SSLServerSocket) identity.context().getServerSocketFactory().createServerSocket();
        try {
            String[] protocols = Arrays.stream(socket.getSupportedProtocols()).filter(TLS::contains).toArray(String[]::new);
            String[] ciphers = Arrays.stream(socket.getSupportedCipherSuites())
                    .filter(CIPHERS::contains).toArray(String[]::new);
            if (protocols.length == 0 || ciphers.length == 0) throw new IOException("Secure TLS is unavailable");
            socket.setEnabledProtocols(protocols);
            socket.setEnabledCipherSuites(ciphers);
            socket.bind(new InetSocketAddress(address, port), 8);
        } catch (IOException | RuntimeException failure) {
            socket.close();
            throw failure;
        }
        listener = socket;
        host = address.getHostAddress() + ":" + listener.getLocalPort();
        expires = monotonicMillis.getAsLong() + WINDOW_MS;
        timer.schedule(this::close, WINDOW_MS, TimeUnit.MILLISECONDS);
        Thread acceptor = new Thread(this::accept, "signboard-https");
        acceptor.start();
    }

    String url() { return "https://" + host; }
    String fingerprint() { return identity.fingerprint(); }
    String code() { return code; }
    boolean paired() { return token != null; }
    boolean open() { return !stopped && monotonicMillis.getAsLong() < expires; }

    private void accept() {
        try {
            while (open()) {
                SSLSocket client = (SSLSocket) listener.accept();
                if (!sameSubnet(client.getInetAddress(), address, prefix) || !open()) {
                    closeSocket(client);
                    continue;
                }
                sockets.add(client);
                try {
                    workers.execute(() -> serve(client));
                } catch (RejectedExecutionException ignored) {
                    closeClient(client);
                }
            }
        } catch (IOException ignored) {
            // Closing the listener wakes the accept loop.
        } finally {
            close();
        }
    }

    static boolean sameSubnet(InetAddress peer, Inet4Address address, int prefix) {
        if (!(peer instanceof Inet4Address) || prefix < 1 || prefix > 32) return false;
        byte[] client = peer.getAddress();
        byte[] local = address.getAddress();
        for (int bit = 0; bit < prefix; bit++) {
            int mask = 128 >>> (bit % 8);
            if ((client[bit / 8] & mask) != (local[bit / 8] & mask)) return false;
        }
        return true;
    }

    private void serve(SSLSocket socket) {
        ScheduledFuture<?> deadline = null;
        try {
            deadline = timer.schedule(() -> closeSocket(socket), 12, TimeUnit.SECONDS);
            socket.setSoTimeout(7000);
            socket.startHandshake();
            InputStream input = new BufferedInputStream(socket.getInputStream());
            OutputStream output = new BufferedOutputStream(socket.getOutputStream());
            try {
                Request request = Request.read(input);
                if (request == null) return;
                if (!host.equals(request.headers.get("host"))) {
                    throw new PlaylistStore.Rejected(421, "Open the exact TV address shown on screen.");
                }
                if (request.method.equals("POST") || request.method.equals("DELETE")) {
                    if (!url().equals(request.headers.get("origin"))) {
                        throw new PlaylistStore.Rejected(403, "Requests must come from the TV dashboard.");
                    }
                }
                if (request.path.equals("/api/assets") && request.method.equals("POST") && authorized(request)) {
                    ScheduledFuture<?> transferDeadline = timer.schedule(() -> closeSocket(socket), 90, TimeUnit.SECONDS);
                    deadline.cancel(false);
                    deadline = transferDeadline;
                }
                route(request, input, output);
            } catch (PlaylistStore.Rejected failure) {
                error(output, failure.status, failure.getMessage());
            } catch (JSONException failure) {
                error(output, 400, "The request contained invalid data.");
            }
        } catch (IOException | RejectedExecutionException ignored) {
            // Disconnected, expired, or malformed clients have no effect on playback.
        } finally {
            if (deadline != null) deadline.cancel(false);
            closeClient(socket);
        }
    }

    private void route(Request request, InputStream input, OutputStream output)
            throws IOException, JSONException, PlaylistStore.Rejected {
        String path = request.path;
        String method = request.method;
        if (method.equals("GET") && STATIC_TYPES.containsKey(path)) {
            try (InputStream file = dashboard.open(path.equals("/") ? "index.html" : path.substring(1))) {
                try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                    copy(file, bytes);
                    respond(output, 200, STATIC_TYPES.get(path), bytes.toByteArray());
                }
            }
            return;
        }
        if (path.equals("/api/pair") && method.equals("POST")) {
            String entered = readJson(request, input).getString("code");
            json(output, 200, new JSONObject().put("token", pair(entered)).toString());
            return;
        }
        if (!path.startsWith("/api/")) throw new PlaylistStore.Rejected(404, "Page not found.");
        if (!authorized(request)) throw new PlaylistStore.Rejected(401, "Pair with the TV to continue.");

        if (path.equals("/api/session") && method.equals("DELETE")) {
            token = null;
            json(output, 200, "{}");
            close();
        } else if (path.equals("/api/playlist") && method.equals("GET")) {
            json(output, 200, store.snapshot());
        } else if (path.equals("/api/playlist") && method.equals("POST")) {
            JSONObject data = readJson(request, input);
            json(output, 200, store.publish(data.toString(), () -> authorized(request)));
        } else if (path.equals("/api/assets") && method.equals("GET")) {
            json(output, 200, store.assetList().toString());
        } else if (path.equals("/api/assets") && method.equals("POST")) {
            String name;
            try {
                name = URLDecoder.decode(request.headers.getOrDefault("x-file-name", ""), "UTF-8");
            } catch (IllegalArgumentException failure) {
                throw new PlaylistStore.Rejected(400, "The media file name was invalid.");
            }
            String id = store.upload(input, request.length, request.headers.getOrDefault("content-type", ""),
                    name, () -> authorized(request));
            json(output, 201, new JSONObject().put("id", id).toString());
        } else if (path.startsWith("/api/assets/")) {
            String id = path.substring("/api/assets/".length());
            if (method.equals("DELETE")) {
                store.remove(id, () -> authorized(request));
                json(output, 200, "{}");
            } else if (method.equals("GET")) {
                Path file = store.asset(id);
                if (file == null) throw new PlaylistStore.Rejected(404, "Media file not found.");
                try (InputStream media = Files.newInputStream(file)) {
                    headers(output, 200, PlaylistStore.mediaType(id), Files.size(file));
                    copy(media, output);
                    output.flush();
                }
            } else {
                throw new PlaylistStore.Rejected(405, "Method not allowed.");
            }
        } else {
            throw new PlaylistStore.Rejected(404, "Endpoint not found.");
        }
    }

    private synchronized String pair(String entered) throws PlaylistStore.Rejected {
        if (!open()) throw new PlaylistStore.Rejected(401, "Open a new editing session on the TV.");
        if (token != null) throw new PlaylistStore.Rejected(409, "This session is already paired.");
        if (attempts >= 8) throw new PlaylistStore.Rejected(429, "Too many attempts. Restart editing on the TV.");
        attempts++;
        String normalized = entered.replace(" ", "").replace("-", "").toUpperCase(Locale.ROOT);
        if (!constantTimeEquals(code, normalized)) {
            throw new PlaylistStore.Rejected(403, "The pairing code does not match.");
        }
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        return token;
    }

    private boolean authorized(Request request) {
        String active = token;
        return open() && active != null
                && constantTimeEquals("Bearer " + active, request.headers.getOrDefault("authorization", ""));
    }

    private static boolean constantTimeEquals(String left, String right) {
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
    }

    private static JSONObject readJson(Request request, InputStream input)
            throws IOException, JSONException, PlaylistStore.Rejected {
        if (request.length < 1 || request.length > PlaylistStore.MAX_JSON) {
            throw new PlaylistStore.Rejected(413, "JSON request is too large or empty.");
        }
        String type = request.headers.getOrDefault("content-type", "");
        if (!type.split(";", 2)[0].trim().equalsIgnoreCase("application/json")) {
            throw new PlaylistStore.Rejected(415, "Use application/json.");
        }
        byte[] body = new byte[request.length];
        new DataInputStream(input).readFully(body);
        return new JSONObject(new String(body, StandardCharsets.UTF_8));
    }

    private static void error(OutputStream output, int status, String message) throws IOException {
        json(output, status, "{\"error\":" + JSONObject.quote(message) + "}");
    }

    private static void json(OutputStream output, int status, String body) throws IOException {
        respond(output, status, "application/json; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private static void respond(OutputStream output, int status, String type, byte[] body) throws IOException {
        headers(output, status, type, body.length);
        output.write(body);
        output.flush();
    }

    private static void headers(OutputStream output, int status, String type, long length) throws IOException {
        String reason = switch (status) {
            case 200 -> "OK";
            case 201 -> "Created";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 409 -> "Conflict";
            case 413 -> "Content Too Large";
            case 415 -> "Unsupported Media Type";
            case 421 -> "Misdirected Request";
            case 429 -> "Too Many Requests";
            case 507 -> "Insufficient Storage";
            default -> "Error";
        };
        String headers = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + length + "\r\n"
                + "Connection: close\r\nCache-Control: no-store\r\n"
                + "X-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n"
                + "X-Robots-Tag: noindex, nofollow\r\nReferrer-Policy: no-referrer\r\n"
                + "Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; "
                + "img-src 'self' blob:; connect-src 'self'; form-action 'none'; "
                + "base-uri 'none'; frame-ancestors 'none'\r\n\r\n";
        output.write(headers.getBytes(StandardCharsets.US_ASCII));
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[16 * 1024];
        for (int count; (count = input.read(buffer)) != -1; ) output.write(buffer, 0, count);
    }

    private void closeClient(SSLSocket socket) {
        sockets.remove(socket);
        closeSocket(socket);
    }

    private static void closeSocket(SSLSocket socket) {
        try { socket.close(); } catch (IOException ignored) { }
    }

    @Override public synchronized void close() {
        if (stopped) return;
        stopped = true;
        token = null;
        try { listener.close(); } catch (IOException ignored) { }
        for (SSLSocket socket : sockets) closeClient(socket);
        workers.shutdownNow();
        timer.shutdownNow();
    }

    private record Request(String method, String path, Map<String, String> headers, int length) {
        static Request read(InputStream input) throws IOException, PlaylistStore.Rejected {
            String line = readLine(input);
            if (line == null) return null;
            String[] start = line.split(" ", -1);
            if (start.length != 3 || !start[2].equals("HTTP/1.1")
                    || !start[1].matches("/[a-zA-Z0-9/._-]*")) {
                throw new PlaylistStore.Rejected(400, "Invalid request line.");
            }
            if (!Set.of("GET", "POST", "DELETE").contains(start[0])) {
                throw new PlaylistStore.Rejected(405, "Method not allowed.");
            }
            Map<String, String> headers = new HashMap<>();
            int size = line.length();
            while ((line = readLine(input)) != null && !line.isEmpty()) {
                size += line.length() + 2;
                int colon = line.indexOf(':');
                if (size > MAX_HEADERS || headers.size() >= 40 || colon < 1
                        || !line.substring(0, colon).matches("[A-Za-z0-9-]+")) {
                    throw new PlaylistStore.Rejected(400, "Invalid request headers.");
                }
                String name = line.substring(0, colon).toLowerCase(Locale.ROOT);
                if (headers.putIfAbsent(name, line.substring(colon + 1).trim()) != null) {
                    throw new PlaylistStore.Rejected(400, "Duplicate request header.");
                }
            }
            if (line == null || headers.containsKey("transfer-encoding") || headers.containsKey("expect")) {
                throw new PlaylistStore.Rejected(400, "Unsupported request framing.");
            }
            String lengthHeader = headers.getOrDefault("content-length", "0");
            if (!lengthHeader.matches("[0-9]{1,9}")) {
                throw new PlaylistStore.Rejected(400, "Invalid content length.");
            }
            int length = Integer.parseInt(lengthHeader);
            if ((length > 0 && !start[0].equals("POST")) || length > PlaylistStore.MAX_UPLOAD) {
                throw new PlaylistStore.Rejected(413, "Unexpected or oversized body.");
            }
            return new Request(start[0], start[1], headers, length);
        }

        private static String readLine(InputStream input) throws IOException, PlaylistStore.Rejected {
            StringBuilder line = new StringBuilder();
            for (int next; (next = input.read()) != -1; ) {
                if (next == '\r' && input.read() == '\n') return line.toString();
                if ((next < 32 && next != '\t') || next > 126 || line.length() >= MAX_LINE) {
                    throw new PlaylistStore.Rejected(400, "Invalid or oversized request header.");
                }
                line.append((char) next);
            }
            return null;
        }
    }
}
