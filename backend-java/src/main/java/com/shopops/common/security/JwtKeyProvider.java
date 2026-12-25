package com.shopops.common.security;

import com.shopops.common.config.AuthProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Loads the RS256 signing key pair from JWT_PRIVATE_KEY_PATH / JWT_PUBLIC_KEY_PATH (PEM).
 * Fails fast on missing, malformed, mismatched or weak keys. Never logs key material.
 */
@Component
public class JwtKeyProvider {
    private static final int MIN_RSA_BITS = 2048;
    private static final byte[] PKCS8_RSA_ALGORITHM_ID = new byte[]{
            0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86,
            (byte) 0xf7, 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00
    };

    private final RSAPrivateKey privateKey;
    private final RSAPublicKey publicKey;
    private final String keyId;
    private final Map<String, Object> publicJwk;

    public JwtKeyProvider(AuthProperties properties) {
        Path privatePath = Path.of(properties.getPrivateKeyPath());
        Path publicPath = Path.of(properties.getPublicKeyPath());
        this.privateKey = loadPrivateKey(privatePath);
        this.publicKey = loadPublicKey(publicPath);
        validatePair(this.privateKey, this.publicKey, privatePath, publicPath);
        this.keyId = thumbprint(this.publicKey);
        this.publicJwk = buildJwk(this.publicKey, this.keyId);
    }

    public RSAPrivateKey privateKey() { return privateKey; }
    public RSAPublicKey publicKey() { return publicKey; }
    public String kid() { return keyId; }
    public Map<String, Object> publicJwk() { return publicJwk; }

    private static RSAPrivateKey loadPrivateKey(Path path) {
        try {
            String pem = Files.readString(path, StandardCharsets.US_ASCII);
            if (pem.contains("BEGIN RSA PRIVATE KEY")) {
                byte[] pkcs1 = decodePem(pem, "RSA PRIVATE KEY");
                byte[] pkcs8 = wrapPkcs1InPkcs8(pkcs1);
                return (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
            }
            byte[] der = decodePem(pem, "PRIVATE KEY");
            return (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (IOException ex) {
            throw new IllegalStateException("JWT private key file is not readable: " + path);
        } catch (Exception ex) {
            throw new IllegalStateException("JWT private key is invalid (expected RSA PKCS#8 PEM): " + path);
        }
    }

    private static RSAPublicKey loadPublicKey(Path path) {
        try {
            String pem = Files.readString(path, StandardCharsets.US_ASCII);
            byte[] der = decodePem(pem, "PUBLIC KEY");
            return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (IOException ex) {
            throw new IllegalStateException("JWT public key file is not readable: " + path);
        } catch (Exception ex) {
            throw new IllegalStateException("JWT public key is invalid (expected RSA X.509 PEM): " + path);
        }
    }

    private static void validatePair(RSAPrivateKey privateKey, RSAPublicKey publicKey,
                                     Path privatePath, Path publicPath) {
        int bits = publicKey.getModulus().bitLength();
        if (bits < MIN_RSA_BITS) {
            throw new IllegalStateException("JWT RSA key must be at least " + MIN_RSA_BITS + " bits");
        }
        if (!privateKey.getModulus().equals(publicKey.getModulus())) {
            throw new IllegalStateException("JWT private/public key mismatch: "
                    + privatePath + " vs " + publicPath);
        }
    }

    private static byte[] decodePem(String pem, String label) {
        String begin = "-----BEGIN " + label + "-----";
        String end = "-----END " + label + "-----";
        int start = pem.indexOf(begin);
        int stop = pem.indexOf(end);
        if (start < 0 || stop < 0 || stop <= start) {
            throw new IllegalArgumentException("PEM label not found");
        }
        String body = pem.substring(start + begin.length(), stop).replaceAll("\\s", "");
        return Base64.getDecoder().decode(body);
    }

    /** Wraps a PKCS#1 RSAPrivateKey DER in a PKCS#8 PrivateKeyInfo for compatibility. */
    private static byte[] wrapPkcs1InPkcs8(byte[] pkcs1) {
        byte[] version = new byte[]{0x02, 0x01, 0x00};
        byte[] octet = der(0x04, pkcs1);
        int contentLen = version.length + PKCS8_RSA_ALGORITHM_ID.length + octet.length;
        byte[] content = new byte[contentLen];
        int pos = 0;
        System.arraycopy(version, 0, content, pos, version.length);
        pos += version.length;
        System.arraycopy(PKCS8_RSA_ALGORITHM_ID, 0, content, pos, PKCS8_RSA_ALGORITHM_ID.length);
        pos += PKCS8_RSA_ALGORITHM_ID.length;
        System.arraycopy(octet, 0, content, pos, octet.length);
        return der(0x30, content);
    }

    private static byte[] der(int tag, byte[] content) {
        byte[] length;
        int len = content.length;
        if (len < 0x80) {
            length = new byte[]{(byte) len};
        } else if (len <= 0xFF) {
            length = new byte[]{(byte) 0x81, (byte) len};
        } else if (len <= 0xFFFF) {
            length = new byte[]{(byte) 0x82, (byte) (len >> 8), (byte) len};
        } else {
            length = new byte[]{(byte) 0x83, (byte) (len >> 16), (byte) (len >> 8), (byte) len};
        }
        byte[] out = new byte[1 + length.length + content.length];
        out[0] = (byte) tag;
        System.arraycopy(length, 0, out, 1, length.length);
        System.arraycopy(content, 0, out, 1 + length.length, content.length);
        return out;
    }

    private static String thumbprint(RSAPublicKey key) {
        String canonical = "{\"e\":\"" + base64UrlUnsigned(key.getPublicExponent())
                + "\",\"kty\":\"RSA\",\"n\":\"" + base64UrlUnsigned(key.getModulus()) + "\"}";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private static Map<String, Object> buildJwk(RSAPublicKey key, String kid) {
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "RSA");
        jwk.put("use", "sig");
        jwk.put("alg", "RS256");
        jwk.put("kid", kid);
        jwk.put("n", base64UrlUnsigned(key.getModulus()));
        jwk.put("e", base64UrlUnsigned(key.getPublicExponent()));
        return jwk;
    }

    private static String base64UrlUnsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            bytes = Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
