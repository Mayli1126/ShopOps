package com.shopops.auth.rate;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal Redis RESP client (no external dependency) used only for atomic auth rate-limit counters.
 * Every call uses a short-timeout connection; failures propagate so the bounded memory fallback
 * kicks in. URLs are never logged.
 */
public class RedisMiniClient {
    private static final int TIMEOUT_MS = 500;

    private final String host;
    private final int port;
    private final int database;
    private final String username;
    private final String password;

    public RedisMiniClient(String redisUrl) {
        URI uri = URI.create(redisUrl == null || redisUrl.isBlank()
                ? "redis://localhost:6379/0" : redisUrl.trim());
        if (!"redis".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalStateException("Unsupported Redis URL scheme");
        }
        if (uri.getHost() == null) {
            throw new IllegalStateException("Redis URL host is missing");
        }
        this.host = uri.getHost();
        this.port = uri.getPort() == -1 ? 6379 : uri.getPort();
        String path = uri.getPath();
        int db = 0;
        if (path != null && path.length() > 1) {
            try {
                db = Integer.parseInt(path.substring(1));
            } catch (NumberFormatException ex) {
                throw new IllegalStateException("Redis URL database must be an integer");
            }
        }
        this.database = db;
        String userInfo = uri.getUserInfo();
        if (userInfo != null && !userInfo.isEmpty()) {
            String[] parts = userInfo.split(":", 2);
            if (parts.length == 2) {
                this.username = parts[0];
                this.password = parts[1];
            } else {
                this.username = null;
                this.password = parts[0];
            }
        } else {
            this.username = null;
            this.password = null;
        }
    }

    public Object command(List<String> args) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
            socket.setSoTimeout(TIMEOUT_MS);
            OutputStream out = new BufferedOutputStream(socket.getOutputStream());
            InputStream in = new BufferedInputStream(socket.getInputStream());
            if (password != null && !password.isEmpty()) {
                List<String> auth = new ArrayList<>();
                auth.add("AUTH");
                if (username != null && !username.isEmpty()) {
                    auth.add(username);
                }
                auth.add(password);
                writeCommand(out, auth);
                out.flush();
                readResponse(in);
            }
            if (database != 0) {
                writeCommand(out, List.of("SELECT", String.valueOf(database)));
                out.flush();
                readResponse(in);
            }
            writeCommand(out, args);
            out.flush();
            return readResponse(in);
        } catch (IOException ex) {
            throw new IllegalStateException("Redis command failed", ex);
        }
    }

    private static void writeCommand(OutputStream out, List<String> args) throws IOException {
        out.write(('*' + String.valueOf(args.size()) + "\r\n").getBytes(StandardCharsets.US_ASCII));
        for (String arg : args) {
            byte[] bytes = arg.getBytes(StandardCharsets.UTF_8);
            out.write(('$' + String.valueOf(bytes.length) + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(bytes);
            out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        }
    }

    private static Object readResponse(InputStream in) throws IOException {
        int prefix = in.read();
        if (prefix == -1) {
            throw new EOFException("Redis closed connection");
        }
        switch (prefix) {
            case '+' -> {
                return readLine(in);
            }
            case '-' -> throw new IllegalStateException("Redis error: " + readLine(in));
            case ':' -> {
                return Long.parseLong(readLine(in));
            }
            case '$' -> {
                int length = Integer.parseInt(readLine(in));
                if (length == -1) {
                    return null;
                }
                byte[] data = in.readNBytes(length);
                readCrlf(in);
                return new String(data, StandardCharsets.UTF_8);
            }
            case '*' -> {
                int count = Integer.parseInt(readLine(in));
                if (count == -1) {
                    return null;
                }
                List<Object> values = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    values.add(readResponse(in));
                }
                return values;
            }
            default -> throw new IOException("Unexpected RESP prefix");
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int previous = -1;
        while (true) {
            int current = in.read();
            if (current == -1) {
                throw new EOFException("Redis closed connection");
            }
            if (previous == '\r' && current == '\n') {
                byte[] bytes = buffer.toByteArray();
                return new String(bytes, 0, bytes.length - 1, StandardCharsets.UTF_8);
            }
            buffer.write(current);
            previous = current;
        }
    }

    private static void readCrlf(InputStream in) throws IOException {
        int cr = in.read();
        int lf = in.read();
        if (cr != '\r' || lf != '\n') {
            throw new IOException("Invalid RESP framing");
        }
    }
}
