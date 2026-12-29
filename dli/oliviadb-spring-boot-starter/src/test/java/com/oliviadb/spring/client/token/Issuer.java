// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.token;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * An OAuth issuer of a test's own, with a key made for the run. The server refuses a token from {@code exp} plus the 60
 * s of clock leeway it documents ({@code guide-agent-access.md}), so one made with {@code exp = now - 57} is accepted
 * for two to three seconds more.
 */
final class Issuer {
    static final int ENDING = -57;

    private final KeyPair keys;
    private final Path jwks;

    Issuer(Path dir) throws GeneralSecurityException, IOException {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
        var key = (RSAPublicKey) keys.getPublic();
        jwks = dir.resolve("jwks.json");
        Files.writeString(jwks, """
                {"keys": [{"kty": "RSA", "kid": "k1", "alg": "RS256", "n": "%s", "e": "%s"}]}
                """.formatted(number(key.getModulus()), number(key.getPublicExponent())));
    }

    /** The members of the server's configuration that trust this issuer. */
    String config() {
        return "\"jwt\": {\"issuer\": \"https://idp.test\", \"audience\": \"urn:oliviadb:test\", \"jwks_file\": \""
                + jwks.toString().replace("\\", "\\\\") + "\"},";
    }

    private static String b64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String number(BigInteger n) {
        byte[] b = n.toByteArray();
        return b64(b[0] == 0 ? Arrays.copyOfRange(b, 1, b.length) : b);
    }

    /** A token of the service {@code app} of tenant {@code shop} that expires {@code lives} seconds from now. */
    String token(int lives) {
        String claims = """
                {"iss": "https://idp.test", "aud": "urn:oliviadb:test", "sub": "app", "azp": "app",
                 "oliviadb_tenant": "shop", "scope": "oliviadb.read oliviadb.write", "exp": %d, "jti": "%s"}
                """.formatted(System.currentTimeMillis() / 1000 + lives, UUID.randomUUID());
        String body = b64("{\"alg\": \"RS256\", \"typ\": \"JWT\", \"kid\": \"k1\"}".getBytes(StandardCharsets.UTF_8))
                + "." + b64(claims.getBytes(StandardCharsets.UTF_8));
        try {
            var signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(keys.getPrivate());
            signature.update(body.getBytes(StandardCharsets.US_ASCII));
            return body + "." + b64(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A token function: tokens of the lifetimes given in turn, then of an hour. It keeps what it gave. */
    final class Tokens implements Supplier<String> {
        final List<String> given = new ArrayList<>();
        private final int[] lives;

        Tokens(int... lives) {
            this.lives = lives;
        }

        @Override
        public synchronized String get() {
            String token = token(given.size() < lives.length ? lives[given.size()] : 3600);
            given.add(token);
            return token;
        }
    }
}
