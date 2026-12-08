package id.iingstd.remote;
import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.X509Certificate;
import javax.net.ssl.*;
import java.util.concurrent.*;

public final class TlsLoopbackTest {
    public static void main(String[] args) throws Exception {
        KeyStore fixture = KeyStore.getInstance("PKCS12");
        try (InputStream key = new FileInputStream("fixture.p12")) { fixture.load(key, "test-only".toCharArray()); }
        String fingerprint = Tls.fingerprint((X509Certificate) fixture.getCertificate("fixture"));
        KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(fixture, "test-only".toCharArray());
        SSLContext serverContext = SSLContext.getInstance("TLS");
        serverContext.init(factory.getKeyManagers(), null, null);
        try (SSLServerSocket server = (SSLServerSocket) serverContext.getServerSocketFactory().createServerSocket(
                Wire.PORT, 2, InetAddress.getLoopbackAddress())) {
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<Integer> served = executor.submit(() -> {
                    try (SSLSocket wrong = (SSLSocket) server.accept()) {
                        try {
                            wrong.startHandshake();
                            if (wrong.getInputStream().read() != -1) throw new AssertionError("sent data to wrong fingerprint");
                        } catch (SSLException rejected) { }
                    }
                    try (SSLSocket valid = (SSLSocket) server.accept()) {
                        valid.getOutputStream().write(valid.getInputStream().read() + 1);
                        valid.getOutputStream().flush();
                        return 1;
                    }
                });
                try (SSLSocket wrong = Tls.connect(InetAddress.getLoopbackAddress().getHostAddress(), "0".repeat(64))) {
                    throw new AssertionError("accepted wrong fingerprint");
                } catch (SSLHandshakeException expected) {}
                try (SSLSocket valid = Tls.connect(InetAddress.getLoopbackAddress().getHostAddress(), fingerprint)) {
                    valid.getOutputStream().write(17);
                    valid.getOutputStream().flush();
                    if (valid.getInputStream().read() != 18) throw new AssertionError("TLS data mismatch");
                }
                if (served.get(5, TimeUnit.SECONDS) != 1) throw new AssertionError();
            } finally { executor.shutdownNow(); }
        }
        System.out.println("PASS: real TLS handshake accepts pinned identity and rejects a wrong fingerprint before application data");
    }
}
