package id.iingstd.remote;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;
import javax.net.ssl.*;
import javax.security.auth.x500.X500Principal;

final class Tls {
    private static final String ALIAS = "remote-control-v1";

    static String fingerprint(X509Certificate cert) throws CertificateException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02X", b & 255));
            return hex.toString();
        } catch (Exception error) { throw new CertificateException(error); }
    }

    static final class Host {
        final SSLContext context;
        final String fingerprint;
        Host(SSLContext context, String fingerprint) { this.context = context; this.fingerprint = fingerprint; }
    }

    static synchronized Host host() throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if (!keys.containsAlias(ALIAS)) {
            KeyPairGenerator gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
            gen.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    .setCertificateSubject(new X500Principal("CN=IING-STD Remote Control"))
                    .setCertificateSerialNumber(new BigInteger(120, new SecureRandom()).add(BigInteger.ONE))
                    .build());
            gen.generateKeyPair();
        }
        KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(keys, null);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(factory.getKeyManagers(), null, null);
        return new Host(ssl, fingerprint((X509Certificate) keys.getCertificate(ALIAS)));
    }

    static SSLSocket connect(String address, String expected) throws Exception {
        if (Wire.fingerprint(expected).isEmpty()) throw new CertificateException("Fingerprint wajib lengkap.");
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new TrustManager[]{new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                throw new CertificateException("Sertifikat klien tidak digunakan");
            }
            public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                if (chain == null || chain.length == 0
                        || !MessageDigest.isEqual(fingerprint(chain[0]).getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                        expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
                    throw new CertificateException("Fingerprint perangkat tidak cocok");
            }
        }}, null);
        SSLSocket socket = (SSLSocket) ssl.getSocketFactory().createSocket();
        try {
            socket.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
            socket.connect(new InetSocketAddress(address, Wire.PORT), 6500);
            socket.setSoTimeout(8000);
            socket.startHandshake();
            return socket;
        } catch (Exception error) {
            socket.close();
            throw error;
        }
    }
}
