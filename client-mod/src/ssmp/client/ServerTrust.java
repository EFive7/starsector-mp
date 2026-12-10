package ssmp.client;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.HexFormat;
import javax.net.ssl.*;

final class ServerTrust {
    static SSLEngine engine(String host, int port, String fingerprint) throws IOException {
        try {
            boolean hasPin = fingerprint != null && !fingerprint.isBlank();
            SSLContext context;
            if (!hasPin) {
                context = SSLContext.getDefault();
            } else {
                byte[] expected = HexFormat.of().parseHex(fingerprint.replace(":", "").trim());
                if (expected.length != 32) throw new IOException("Expected a SHA-256 certificate fingerprint");
                X509TrustManager pin = new X509TrustManager() {
                    public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                        if (chain == null || chain.length == 0) throw new CertificateException("Missing TLS certificate");
                        chain[0].checkValidity();
                        try {
                            if (!MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded())))
                                throw new CertificateException("Server certificate fingerprint mismatch");
                        } catch (java.security.NoSuchAlgorithmException ex) { throw new CertificateException(ex); }
                    }
                    public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                        throw new CertificateException("Client certificates unsupported");
                    }
                    public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                };
                context = SSLContext.getInstance("TLS");
                context.init(null, new TrustManager[]{pin}, null);
            }
            SSLEngine engine = context.createSSLEngine(host, port);
            engine.setUseClientMode(true);
            SSLParameters params = engine.getSSLParameters();
            params.setProtocols(new String[]{"TLSv1.3"});
            if (!hasPin) params.setEndpointIdentificationAlgorithm("HTTPS");
            engine.setSSLParameters(params);
            return engine;
        } catch (GeneralSecurityException | IllegalArgumentException ex) { throw new IOException("TLS configuration: " + ex.getMessage(), ex); }
    }
}
