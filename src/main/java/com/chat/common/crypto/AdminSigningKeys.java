package com.chat.common.crypto;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.PosixFileAttributeView;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

public final class AdminSigningKeys {
    public static final String ALGORITHM = "Ed25519";

    private AdminSigningKeys() {
    }

    public static PrivateKey readPrivateKey(Path path) throws IOException, GeneralSecurityException {
        return KeyFactory.getInstance(ALGORITHM).generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(path)));
    }

    public static PublicKey readPublicKey(Path path) throws IOException, GeneralSecurityException {
        return KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(Files.readAllBytes(path)));
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("Supply the paths for the private PKCS#8 and public X.509 key files.");
        }
        Path privateFile = Path.of(args[0]);
        Path publicFile = Path.of(args[1]);
        var keyPair = KeyPairGenerator.getInstance(ALGORITHM).generateKeyPair();
        if (Files.getFileStore(privateFile.toAbsolutePath().getParent())
                .supportsFileAttributeView(PosixFileAttributeView.class)) {
            Files.createFile(privateFile, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else {
            Files.createFile(privateFile);
        }
        try {
            Files.write(privateFile, keyPair.getPrivate().getEncoded(), StandardOpenOption.WRITE);
            Files.write(publicFile, keyPair.getPublic().getEncoded(), StandardOpenOption.CREATE_NEW);
        } catch (IOException e) {
            try {
                Files.delete(privateFile);
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }
}