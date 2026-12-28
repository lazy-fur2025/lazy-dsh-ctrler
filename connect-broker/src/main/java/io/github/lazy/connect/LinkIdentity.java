package io.github.lazy.connect;

import android.net.ssl.SSLSockets;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;

import javax.net.ssl.*;

final class LinkIdentity implements AutoCloseable {
    private static final String PREFIX = "dsh.connect.usb.";
    private final String alias = PREFIX + Protocol.id();
    private final KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    private final KeyPair key;

    LinkIdentity() throws Exception {
        store.load(null);
        // The link runs on one serial worker. Clean up orphaned aliases from a prior process death.
        for (String a : Collections.list(store.aliases())) if (a.startsWith(PREFIX)) store.deleteEntry(a);
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC", "AndroidKeyStore");
        g.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
                .setCertificateNotAfter(new Date(System.currentTimeMillis() + 5_400_000))
                .build());
        key = g.generateKeyPair();
        if (key.getPrivate().getEncoded() != null) throw new GeneralSecurityException();
    }

    byte[] publicKey() { return key.getPublic().getEncoded(); }

    @Override public void close() throws Exception { store.deleteEntry(alias); }

    private static X509Certificate parse(String text) throws Exception {
        byte[] der = Base64.decode(text, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        X509Certificate cert = (X509Certificate)CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der));
        cert.checkValidity();
        if (!Arrays.equals(der, cert.getEncoded()) || !(cert.getPublicKey() instanceof ECPublicKey)
                || ((ECPublicKey)cert.getPublicKey()).getParams().getCurve().getField().getFieldSize() != 256
                || !"1.2.840.10045.4.3.2".equals(cert.getSigAlgOID())
                || cert.getNotAfter().getTime() > System.currentTimeMillis() + 5_400_000)
            throw new CertificateException();
        return cert;
    }

    private static void checkLeaf(X509Certificate leaf, X509Certificate root, String usage) throws Exception {
        leaf.verify(root.getPublicKey());
        if (!leaf.getIssuerX500Principal().equals(root.getSubjectX500Principal())
                || leaf.getBasicConstraints() >= 0 || leaf.getKeyUsage() == null || !leaf.getKeyUsage()[0]
                || !Collections.singletonList(usage).equals(leaf.getExtendedKeyUsage()))
            throw new CertificateException();
    }

    SSLSocket socket(String[] p, Socket raw, String address, int port) throws Exception {
        X509Certificate ca = parse(p[4]), server = parse(p[5]), client = parse(p[6]);
        ca.verify(ca.getPublicKey());
        if (ca.getBasicConstraints() < 0 || ca.getKeyUsage() == null || !ca.getKeyUsage()[5])
            throw new CertificateException();
        checkLeaf(client, ca, "1.3.6.1.5.5.7.3.2");
        checkLeaf(server, ca, "1.3.6.1.5.5.7.3.1");
        if (!Arrays.equals(publicKey(), client.getPublicKey().getEncoded())) throw new CertificateException();
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null);
        trust.setCertificateEntry("usb", ca);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trust);
        final X509ExtendedTrustManager system = (X509ExtendedTrustManager)tmf.getTrustManagers()[0];
        final X509ExtendedTrustManager peer = new X509ExtendedTrustManager() {
            @Override public void checkServerTrusted(X509Certificate[] chain, String auth, Socket socket)
                    throws CertificateException {
                system.checkServerTrusted(chain, auth, socket);
                if (chain.length == 0 || !server.equals(chain[0])) throw new CertificateException();
            }
            @Override public void checkServerTrusted(X509Certificate[] c, String a, SSLEngine e) throws CertificateException { throw new CertificateException(); }
            @Override public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException { throw new CertificateException(); }
            @Override public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException { throw new CertificateException(); }
            @Override public void checkClientTrusted(X509Certificate[] c, String a, Socket s) throws CertificateException { throw new CertificateException(); }
            @Override public void checkClientTrusted(X509Certificate[] c, String a, SSLEngine e) throws CertificateException { throw new CertificateException(); }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[] {ca}; }
        };
        X509ExtendedKeyManager identity = new X509ExtendedKeyManager() {
            @Override public String[] getClientAliases(String type, Principal[] issuers) {
                return type != null && type.startsWith("EC") ? new String[]{alias} : null;
            }
            @Override public String chooseClientAlias(String[] types, Principal[] issuers, Socket s) {
                if (types != null) for (String type : types) if (getClientAliases(type, issuers) != null) return alias;
                return null;
            }
            @Override public PrivateKey getPrivateKey(String name) { return alias.equals(name) ? key.getPrivate() : null; }
            @Override public X509Certificate[] getCertificateChain(String name) {
                return alias.equals(name) ? new X509Certificate[]{client, ca} : null;
            }
            @Override public String[] getServerAliases(String t, Principal[] i) { return null; }
            @Override public String chooseServerAlias(String t, Principal[] i, Socket s) { return null; }
        };
        SSLContext context = SSLContext.getInstance("TLSv1.3");
        context.init(new KeyManager[]{identity}, new TrustManager[]{peer}, null);
        return raw == null ? (SSLSocket)context.getSocketFactory().createSocket() :
                (SSLSocket)context.getSocketFactory().createSocket(raw, address, port, true);
    }

    static void authenticate(SSLSocket socket, int port) throws Exception {
        if (!socket.isConnected()) socket.connect(new InetSocketAddress("127.0.0.1", port), 4000);
        socket.setSoTimeout(6500);
        SSLParameters params = socket.getSSLParameters();
        params.setEndpointIdentificationAlgorithm("HTTPS");
        params.setProtocols(new String[]{"TLSv1.3"});
        socket.setSSLParameters(params);
        SSLSockets.setUseSessionTickets(socket, false);
        socket.startHandshake();
        SSLSession s = socket.getSession();
        if (!"TLSv1.3".equals(s.getProtocol()) || s.getLocalCertificates() == null
                || !("TLS_AES_128_GCM_SHA256".equals(s.getCipherSuite()) ||
                     "TLS_AES_256_GCM_SHA384".equals(s.getCipherSuite()))) throw new SSLHandshakeException("profile");
        s.invalidate();
    }
}
