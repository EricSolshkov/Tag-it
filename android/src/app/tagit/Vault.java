package app.tagit;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class Vault {
    private static final String ALIAS = "tagit.pairing.v1";
    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return gen.generateKey();
    }
    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("pairing", Context.MODE_PRIVATE);
    }
    static void save(Context c, Pairing p) throws Exception {
        Cipher crypt = Cipher.getInstance("AES/GCM/NoPadding");
        crypt.init(Cipher.ENCRYPT_MODE,key());
        crypt.updateAAD(p.origin.getBytes(StandardCharsets.UTF_8));
        byte[] result=crypt.doFinal(p.key.getBytes(StandardCharsets.UTF_8));
        if (!prefs(c).edit().putString("origin",p.origin)
                .putString("iv",Base64.encodeToString(crypt.getIV(),Base64.NO_WRAP))
                .putString("cipher",Base64.encodeToString(result,Base64.NO_WRAP)).commit())
            throw new java.io.IOException();
    }
    static Pairing read(Context c) throws Exception {
        SharedPreferences pref = prefs(c);
        String host = pref.getString("origin","");
        if (host.isEmpty()) return null;
        Cipher crypt = Cipher.getInstance("AES/GCM/NoPadding");
        crypt.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(pref.getString("iv",""),Base64.NO_WRAP)));
        crypt.updateAAD(host.getBytes(StandardCharsets.UTF_8));
        return Pairing.parse(host, new String(crypt.doFinal(Base64.decode(pref.getString("cipher",""),Base64.NO_WRAP)),
                StandardCharsets.UTF_8), null);
    }
}
