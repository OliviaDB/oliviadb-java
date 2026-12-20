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

    /** OliviaDB/oliviadb#685: a reset during the handshake is a connection failure, not a trust failure. */
    @Test
    void aResetDuringTheHandshakeIsRetryableWithoutTheCaHint() {
        var cause = new SSLHandshakeException("Remote host terminated the handshake");
        cause.initCause(new java.io.EOFException("SSL peer shut down incorrectly"));
        var e = OliviaDbException.unavailable("POST /v1/memory/recall: " + cause.getMessage(), cause);
        assertTrue(e.retryable());
        assertFalse(e.getMessage().contains("caFile"), e.getMessage());
    }

    @Test
    void aCertificateExceptionInTheCauseChainIsNotRetryable() {
        var cause = new SSLHandshakeException("handshake_failure");
        cause.initCause(new java.security.cert.CertificateException("no trust anchor"));
        var e = OliviaDbException.unavailable("x", cause);
        assertFalse(e.retryable());
        assertTrue(e.getMessage().contains("caFile"), e.getMessage());
    }
}
