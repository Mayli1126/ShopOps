package com.shopops.common.config;

import org.springframework.boot.autoconfigure.amqp.RabbitConnectionDetails;
import org.springframework.boot.autoconfigure.amqp.RabbitProperties;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Parses RABBITMQ_URL (amqp/amqps URI) and URL-decodes credentials and vhost. */
public final class RabbitMqUrlParser {
    private RabbitMqUrlParser() {
    }

    public static RabbitConnectionDetails parse(String addresses, RabbitProperties properties) {
        if (addresses == null || addresses.isBlank()) {
            throw new IllegalStateException("RabbitMQ URL is empty");
        }
        List<RabbitConnectionDetails.Address> parsed = new ArrayList<>();
        String username = null;
        String password = null;
        String virtualHost = null;
        for (String raw : addresses.split(",")) {
            String value = raw.trim();
            if (value.isEmpty()) {
                continue;
            }
            if (value.startsWith("amqp://") || value.startsWith("amqps://")) {
                URI uri;
                try {
                    uri = new URI(value);
                } catch (URISyntaxException ex) {
                    throw new IllegalStateException("Invalid RabbitMQ URL", ex);
                }
                String host = uri.getHost();
                if (host == null || host.isBlank()) {
                    throw new IllegalStateException("RabbitMQ URL host is missing");
                }
                boolean secure = "amqps".equalsIgnoreCase(uri.getScheme());
                int port = uri.getPort() > 0 ? uri.getPort() : (secure ? 5671 : 5672);
                parsed.add(new RabbitConnectionDetails.Address(host, port));
                if (parsed.size() == 1) {
                    String rawUserInfo = uri.getRawUserInfo();
                    if (rawUserInfo != null && !rawUserInfo.isEmpty()) {
                        String[] parts = rawUserInfo.split(":", 2);
                        username = decode(parts[0]);
                        password = parts.length > 1 ? decode(parts[1]) : "";
                    }
                    String rawPath = uri.getRawPath();
                    if (rawPath == null || rawPath.isEmpty() || "/".equals(rawPath)) {
                        virtualHost = "/";
                    } else {
                        String encoded = rawPath.startsWith("/") ? rawPath.substring(1) : rawPath;
                        virtualHost = encoded.isEmpty() ? "/" : decode(encoded);
                    }
                }
            } else {
                int sep = value.lastIndexOf(':');
                if (sep > 0) {
                    String host = value.substring(0, sep);
                    int port;
                    try {
                        port = Integer.parseInt(value.substring(sep + 1));
                    } catch (NumberFormatException ex) {
                        throw new IllegalStateException("Invalid RabbitMQ address port");
                    }
                    parsed.add(new RabbitConnectionDetails.Address(host, port));
                } else {
                    parsed.add(new RabbitConnectionDetails.Address(value, 5672));
                }
            }
        }
        if (parsed.isEmpty()) {
            throw new IllegalStateException("RabbitMQ URL has no address");
        }
        if (username == null && properties != null) {
            username = properties.determineUsername();
        }
        if (password == null && properties != null) {
            password = properties.determinePassword();
        }
        if (virtualHost == null && properties != null) {
            virtualHost = properties.determineVirtualHost();
        }
        return new ParsedRabbitConnectionDetails(username, password,
                virtualHost == null ? "/" : virtualHost, List.copyOf(parsed));
    }

    private static String decode(String value) {
        // Preserve literal '+' characters; only percent escapes are URL-encoded in URI components.
        return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    private record ParsedRabbitConnectionDetails(String username, String password,
                                                 String virtualHost,
                                                 List<Address> addresses)
            implements RabbitConnectionDetails {
        @Override
        public String getUsername() {
            return username;
        }

        @Override
        public String getPassword() {
            return password;
        }

        @Override
        public String getVirtualHost() {
            return virtualHost;
        }

        @Override
        public List<Address> getAddresses() {
            return addresses;
        }
    }
}
