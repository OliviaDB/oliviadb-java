// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Trust for a server whose certificate names another host than the URL does. The JDK's HTTP client
 * has no option for that name: it checks the host of the URL, unless the trust manager is an
 * extended one, which then answers for the name check too. This one verifies the chain as the JDK
 * does and then requires the given name among the certificate's subject alternative names (RFC 6125:
 * no common name, a wildcard only as the whole left-most label).
 */
final class ServerNameTrust extends X509ExtendedTrustManager {
    private final X509TrustManager chain;
    private final String name;

    private ServerNameTrust(X509TrustManager chain, String name) {
        this.chain = chain;
        this.name = name;
    }

    /** {@code caFile} null: the JDK's trusted roots. */
    static SSLContext context(Path caFile, String name) throws GeneralSecurityException, IOException {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(caFile == null ? (KeyStore) null : NativeClient.trustStore(caFile));
        for (TrustManager t : tmf.getTrustManagers()) {
            if (t instanceof X509TrustManager x) {
                SSLContext ctx = SSLContext.getInstance("TLS");
                ctx.init(null, new TrustManager[] {new ServerNameTrust(x, name)}, null);
                return ctx;
            }
        }
        throw new GeneralSecurityException("the JDK has no X.509 trust manager");
    }

    private void server(X509Certificate[] certs, String authType) throws CertificateException {
        chain.checkServerTrusted(certs, authType);
        if (!names(certs[0], name)) {
            throw new CertificateException("the server's certificate does not carry the name " + name);
        }
    }

    static boolean names(X509Certificate cert, String name) throws CertificateException {
        Collection<List<?>> sans = cert.getSubjectAlternativeNames();
        if (sans == null) {
            return false;
        }
        boolean ip = name.matches("[0-9.]+") || name.contains(":");
        String want = name.toLowerCase(Locale.ROOT);
        for (List<?> san : sans) {
            int type = (Integer) san.get(0);
            if (ip && type == 7 && sameAddress((String) san.get(1), name)) {
                return true;
            }
            if (!ip && type == 2 && matches(((String) san.get(1)).toLowerCase(Locale.ROOT), want)) {
                return true;
            }
        }
        return false;
    }

    static boolean matches(String pattern, String host) {
        if (pattern.startsWith("*.")) {
            int dot = host.indexOf('.');
            String rest = pattern.substring(1);
            return dot > 0 && rest.indexOf('.', 1) > 0 && host.substring(dot).equals(rest);
        }
        return pattern.equals(host);
    }

    private static boolean sameAddress(String a, String b) {
        try {
            // Both are address literals: no name is looked up.
            return InetAddress.getByName(a).equals(InetAddress.getByName(b));
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public void checkServerTrusted(X509Certificate[] certs, String authType) throws CertificateException {
        server(certs, authType);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] certs, String authType, Socket socket)
            throws CertificateException {
        server(certs, authType);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] certs, String authType, SSLEngine engine)
            throws CertificateException {
        server(certs, authType);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] certs, String authType) throws CertificateException {
        throw new CertificateException("this trust manager is for servers");
    }

    @Override
    public void checkClientTrusted(X509Certificate[] certs, String authType, Socket socket)
            throws CertificateException {
        throw new CertificateException("this trust manager is for servers");
    }

    @Override
    public void checkClientTrusted(X509Certificate[] certs, String authType, SSLEngine engine)
            throws CertificateException {
        throw new CertificateException("this trust manager is for servers");
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        return chain.getAcceptedIssuers();
    }
}
