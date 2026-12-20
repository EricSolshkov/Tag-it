import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;

class Sign {
    public static void main(String[] args) throws Exception {
        File target = new File(args[0]);
        if (args.length == 3) {
            char[] password = System.getenv("TAGIT_BUILD_PWD").toCharArray();
            KeyStore store = KeyStore.getInstance("PKCS12");
            // Release signing reads the PKCS#12 directly from the runner's environment.
            try (InputStream stream = args[1].equals("-")
                    ? new ByteArrayInputStream(Base64.getDecoder().decode(System.getenv("TAGIT_KEYSTORE_BASE64")))
                    : new FileInputStream(args[1])) {
                store.load(stream,password);
            }
            PrivateKey key = (PrivateKey) store.getKey("tag-it",password);
            Arrays.fill(password, '\0');
            if (key == null) throw new KeyStoreException("Missing private key under alias tag-it");
            X509Certificate cert = (X509Certificate) store.getCertificate("tag-it");
            var identity = new ApkSigner.SignerConfig.Builder("TagIt", key, List.of(cert)).build();
            new ApkSigner.Builder(List.of(identity))
                .setInputApk(new File(args[2])).setOutputApk(target)
                .setV1SigningEnabled(false).setV2SigningEnabled(true)
                .setV3SigningEnabled(true).setV4SigningEnabled(false)
                .setDebuggableApkPermitted(false).build().sign();
        }
        var result = new ApkVerifier.Builder(target).build().verify();
        for (var err : result.getAllErrors()) System.err.println(err);
        if (!result.isVerified() || !result.isVerifiedUsingV2Scheme() || !result.isVerifiedUsingV3Scheme())
            throw new GeneralSecurityException("Signature validation failed");
        byte[] der = result.getSignerCertificates().get(0).getEncoded();
        String fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(der));
        System.out.println("Signature verified (v2 + v3). Certificate SHA-256: " + fingerprint);
    }
}
