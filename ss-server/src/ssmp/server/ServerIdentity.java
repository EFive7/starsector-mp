package ssmp.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;
import javax.net.ssl.*;

final class ServerIdentity {
    static SSLContext load() throws IOException {
        try {
            if (System.getProperty("javax.net.ssl.keyStore") != null) return SSLContext.getDefault();
            Path directory = Path.of(System.getProperty("user.home"), ".starsector-mp");
            if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                var mode = java.nio.file.attribute.PosixFilePermissions.fromString("rwx------");
                Files.createDirectories(directory, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(mode));
                Files.setPosixFilePermissions(directory, mode);
            } else Files.createDirectories(directory);
            Path identity = directory.resolve("identity.p12");
            Path secret = directory.resolve("identity.pass");
            try (var lockFile = java.nio.channels.FileChannel.open(directory.resolve("identity.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE); var lock = lockFile.lock()) {
                if (!Files.exists(secret)) {
                    if (Files.exists(identity)) throw new IOException("TLS identity password is missing");
                    byte[] bytes = new byte[32];
                    new SecureRandom().nextBytes(bytes);
                    Files.writeString(secret, HexFormat.of().formatHex(bytes), StandardOpenOption.CREATE_NEW);
                    if (Files.getFileStore(secret).supportsFileAttributeView("posix"))
                        Files.setPosixFilePermissions(secret, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                }
                String password = Files.readString(secret).trim();
                if (!Files.exists(identity)) {
                    String tool = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
                    Path temp = Files.createTempDirectory(directory, "key-");
                    Path store = temp.resolve("new.p12");
                    try {
                        ProcessBuilder builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", tool).toString(),
                                "-genkeypair", "-alias", "server", "-dname", "CN=Starsector Multiplayer",
                                "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "3650",
                                "-keystore", store.toString(), "-storetype", "PKCS12", "-storepass:env", "SSMP_STORE_PASS");
                        builder.environment().put("SSMP_STORE_PASS", password);
                        if (builder.inheritIO().start().waitFor() != 0) throw new IOException("TLS identity creation failed");
                        Files.move(store, identity, StandardCopyOption.ATOMIC_MOVE);
                    } finally { Files.deleteIfExists(store); Files.deleteIfExists(temp); }
                }
                KeyStore keys = KeyStore.getInstance("PKCS12");
                try (InputStream in = Files.newInputStream(identity)) { keys.load(in, password.toCharArray()); }
                KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                km.init(keys, password.toCharArray());
                SSLContext context = SSLContext.getInstance("TLS");
                context.init(km.getKeyManagers(), null, null);
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(keys.getCertificate("server").getEncoded());
                System.out.println("[ss-server] serverCertificateSha256=" + HexFormat.of().formatHex(digest));
                return context;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("TLS identity creation interrupted", e);
        } catch (GeneralSecurityException e) { throw new IOException("TLS identity could not be loaded", e); }
    }
}
