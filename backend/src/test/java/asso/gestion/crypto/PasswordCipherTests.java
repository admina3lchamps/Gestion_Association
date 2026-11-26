package asso.gestion.crypto;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

/** Chiffrement AES-GCM des mots de passe « Administratif » : aller-retour, valeurs en clair, clé invalide. */
class PasswordCipherTests {

    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

    private final PasswordCipher cipher = new PasswordCipher(KEY, "", "admin-passwords-key", "");

    @Test
    void roundTripWithRandomIv() {
        String a = cipher.encrypt("Mot de passe é€");
        String b = cipher.encrypt("Mot de passe é€");
        assertTrue(a.startsWith("enc:v1:"), a);
        assertNotEquals(a, b, "IV aléatoire pour chaque valeur");
        assertEquals("Mot de passe é€", cipher.decrypt(a));
        assertEquals("Mot de passe é€", cipher.decrypt(b));
        assertNull(cipher.encrypt(null));
        assertNull(cipher.decrypt(null));
        assertEquals(a, cipher.encryptIfNeeded(a));
    }

    @Test
    void legacyPlaintextIsReturnedUnchanged() {
        assertEquals("Exemple-MotDePasse", cipher.decrypt("Exemple-MotDePasse"));
    }

    @Test
    void tamperedOrForeignValuesAreRejected() {
        String encrypted = cipher.encrypt("secret");
        byte[] data = Base64.getDecoder().decode(encrypted.substring(PasswordCipher.PREFIX.length()));
        data[data.length - 1] ^= 1;
        String tampered = PasswordCipher.PREFIX + Base64.getEncoder().encodeToString(data);
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(tampered));
        assertNull(cipher.decryptOrNull(tampered));

        byte[] otherKey = new byte[32];
        otherKey[0] = 1;
        PasswordCipher other = new PasswordCipher(Base64.getEncoder().encodeToString(otherKey), "", "s", "");
        assertThrows(IllegalStateException.class, () -> other.decrypt(encrypted));
    }

    @Test
    void withoutAnyKeySourcePasswordsStayInClear() {
        PasswordCipher none = new PasswordCipher("", "", "admin-passwords-key", "");
        assertFalse(none.available());
        assertEquals("secret", none.encrypt("secret"));
        assertEquals("secret", none.decrypt("secret"));
    }

    @Test
    void encryptedValueWithoutAnyKeySourceSaysThatNoKeyIsConfigured() {
        String encrypted = cipher.encrypt("secret");
        PasswordCipher none = new PasswordCipher("", "", "admin-passwords-key", "");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> none.decrypt(encrypted));
        assertTrue(e.getMessage().contains("aucune clé de chiffrement n'est configurée"), e.getMessage());
        assertFalse(e.getMessage().contains("Key Vault)"), e.getMessage());
        assertFalse(e.getMessage().contains("réessayez"), e.getMessage());
        assertNull(none.decryptOrNull(encrypted));
    }

    @Test
    void invalidKeyIsReported() {
        PasswordCipher shortKey = new PasswordCipher(Base64.getEncoder().encodeToString(new byte[16]), "", "s", "");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> shortKey.encrypt("x"));
        assertTrue(e.getMessage().contains("32 octets"), e.getMessage());
    }
}
