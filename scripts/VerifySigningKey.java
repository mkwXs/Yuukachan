import java.io.File;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;

class VerifySigningKey {
    private static String requireEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing signing input " + name + ".");
        }
        return value;
    }

    private static void verify() {
        File file = new File(requireEnvironment("ANDROID_KEYSTORE_PATH"));
        String alias = requireEnvironment("ANDROID_KEY_ALIAS");
        String expected = requireEnvironment("ANDROID_CERT_SHA256").replace(":", "").trim().toLowerCase(Locale.ROOT);
        char[] storePassword = requireEnvironment("ANDROID_STORE_PASSWORD").toCharArray();
        char[] keyPassword = requireEnvironment("ANDROID_KEY_PASSWORD").toCharArray();
        try {
            KeyStore store;
            try {
                store = KeyStore.getInstance(file, storePassword);
            } catch (Exception unused) {
                throw new IllegalArgumentException("The restored keystore cannot be read with the configured store password.");
            }
            if (!store.getType().equalsIgnoreCase("PKCS12")) {
                throw new IllegalArgumentException("The restored keystore does not match the historical PKCS12 format.");
            }
            try {
                if (!store.isKeyEntry(alias)) {
                    throw new IllegalArgumentException("The configured alias does not identify a private key entry.");
                }
            } catch (java.security.KeyStoreException unused) {
                throw new IllegalArgumentException("The keystore alias could not be verified.");
            }
            try {
                if (!(store.getKey(alias, keyPassword) instanceof PrivateKey)) {
                    throw new IllegalArgumentException("The configured entry does not contain a private signing key.");
                }
            } catch (java.security.GeneralSecurityException unused) {
                throw new IllegalArgumentException("The signing key cannot be read with the configured key password.");
            }
            String fingerprint;
            try {
                Certificate certificate = store.getCertificate(alias);
                if (certificate == null) throw new IllegalArgumentException("The configured alias has no certificate.");
                fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
            } catch (java.security.GeneralSecurityException unused) {
                throw new IllegalArgumentException("Unable to read the signing certificate.");
            }
            if (!fingerprint.equals(expected)) {
                throw new IllegalArgumentException("Keystore certificate SHA-256 does not match ANDROID_CERT_SHA256.");
            }
            System.out.println("Verified PKCS12 keystore, private-key alias and certificate SHA-256 " + fingerprint);
        } finally {
            Arrays.fill(storePassword, '\0');
            Arrays.fill(keyPassword, '\0');
        }
    }

    public static void main(String[] args) {
        try {
            verify();
        } catch (IllegalArgumentException failure) {
            System.err.println(failure.getMessage());
            System.exit(1);
        }
    }
}
