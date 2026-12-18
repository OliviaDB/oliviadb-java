// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;

/** OliviaDB/oliviadb#400: an untrusted certificate is "the request did not reach the server", not retryable overload. */
class TlsFailureTest {
    @Test
    void untrustedCertificateIsNotRetryable() {
        var cause = new SSLHandshakeException("PKIX path building failed");
        var e = OliviaDbException.unavailable("GET /v1/state/get: " + cause.getMessage(), cause);
        assertInstanceOf(OliviaDbException.UnavailableException.class, e);
        assertFalse(e.retryable());
        assertTrue(e.getMessage().contains("did not reach the server"), e.getMessage());
    }

    @Test
    void aRefusedConnectionStaysRetryable() {
        var e = OliviaDbException.unavailable("x", new java.net.ConnectException("refused"));
        assertTrue(e.retryable());
    }
}
