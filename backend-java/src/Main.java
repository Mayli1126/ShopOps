import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

/**
 * T01 minimal placeholder for the ShopOps Java backend.
 * T02 replaces this with the Spring Boot modular monolith skeleton.
 */
public final class Main {
    private static final String SERVICE = "backend-java";

    private Main() {
    }

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        server.createContext("/actuator/health", exchange -> respond(exchange, 200,
                "{\"status\":\"UP\",\"service\":\"" + SERVICE + "\",\"placeholder\":true}"));
        server.createContext("/api/ops/health", exchange -> respond(exchange, 200,
                "{\"status\":\"UP\",\"service\":\"" + SERVICE + "\",\"placeholder\":true}"));
        server.createContext("/", exchange -> respond(exchange, 404,
                "{\"code\":\"NOT_FOUND\",\"message\":\"T01 placeholder: endpoint not implemented\",\"service\":\"" + SERVICE + "\"}"));

        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(1)));
        server.start();
        System.out.println("ShopOps " + SERVICE + " T01 placeholder listening on port " + port);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
