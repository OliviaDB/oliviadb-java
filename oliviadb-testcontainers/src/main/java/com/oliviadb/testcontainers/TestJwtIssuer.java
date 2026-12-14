// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.testcontainers;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ephemeral ES256 (P-256) JWT issuer for tests so a running OliviaDB server can authenticate
 * fresh tenants on demand via bearer tokens without modifying config or restarting the server.
 */
final class TestJwtIssuer {
    static final String ISSUER = "oliviadb-test";
    static final String AUDIENCE = "oliviadb-test";
    static final String TENANT_CLAIM = "oliviadb_tenant";
    private static final String KID = "test-1";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private final KeyPair keyPair;
    private final String jwksJson;

    TestJwtIssuer() {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
            kpg.initialize(new ECGenParameterSpec("secp256r1"));
            this.keyPair = kpg.generateKeyPair();
            ECPublicKey pub = (ECPublicKey) keyPair.getPublic();
            Map<String, Object> jwk = new LinkedHashMap<>();
            jwk.put("kty", "EC");
            jwk.put("crv", "P-256");
            jwk.put("alg", "ES256");
            jwk.put("use", "sig");
            jwk.put("kid", KID);
            jwk.put("x", B64.encodeToString(unsigned32(pub.getW().getAffineX())));
            jwk.put("y", B64.encodeToString(unsigned32(pub.getW().getAffineY())));
            this.jwksJson = JSON.writeValueAsString(Map.of("keys", List.of(jwk)));
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("failed to initialize test JWT issuer: " + e.getMessage(), e);
        }
    }

    String jwksJson() {
        return jwksJson;
    }

    String mint(String tenant, String principal, Map<String, String> attrs, List<String> profiles) {
        try {
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("alg", "ES256");
            header.put("typ", "JWT");
            header.put("kid", KID);

            long now = Instant.now().getEpochSecond();
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", ISSUER);
            claims.put("aud", AUDIENCE);
            claims.put("sub", principal);
            claims.put(TENANT_CLAIM, tenant);
            claims.put("iat", now);
            claims.put("exp", now + 3600L);
            List<String> scopes =
                    profiles.stream().map(TestJwtIssuer::profileScope).toList();
            claims.put("scope", String.join(" ", scopes));
            for (var entry : attrs.entrySet()) {
                claims.putIfAbsent(entry.getKey(), entry.getValue());
            }

            String h = B64.encodeToString(JSON.writeValueAsBytes(header));
            String p = B64.encodeToString(JSON.writeValueAsBytes(claims));
            String signingInput = h + "." + p;
            Signature sig = Signature.getInstance("SHA256withECDSAinP1363Format");
            sig.initSign(keyPair.getPrivate());
            sig.update(signingInput.getBytes(StandardCharsets.UTF_8));
            String s = B64.encodeToString(sig.sign());
            return signingInput + "." + s;
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("failed to sign test JWT: " + e.getMessage(), e);
        }
    }

    private static String profileScope(String profile) {
        return profile.startsWith("oliviadb.") ? profile : "oliviadb." + profile;
    }

    private static byte[] unsigned32(BigInteger value) {
        byte[] raw = value.toByteArray();
        byte[] out = new byte[32];
        if (raw.length == 32) {
            return raw;
        }
        if (raw.length > 32) {
            System.arraycopy(raw, raw.length - 32, out, 0, 32);
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
        }
        return out;
    }
}
