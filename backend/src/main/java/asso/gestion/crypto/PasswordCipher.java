package asso.gestion.crypto;

import com.azure.core.exception.ResourceNotFoundException;
import com.azure.identity.DefaultAzureCredentialBuilder;
import com.azure.security.keyvault.secrets.SecretClient;
import com.azure.security.keyvault.secrets.SecretClientBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Chiffrement des mots de passe de l'onglet « Administratif » (AES-256-GCM, IV aléatoire de 12 octets par valeur).
 * Valeur stockée : {@code enc:v1:} + Base64(IV || texte chiffré || tag).
 * <p>
 * Clé (32 octets) lue une fois puis gardée en mémoire, dans l'ordre :
 * <ol>
 *   <li>propriété {@code asso.secrets.password-key} (variable ORG_PASSWORD_KEY, Base64) : développement et tests ;</li>
 *   <li>secret {@code asso.secrets.password-key-secret} du coffre Azure Key Vault {@code asso.secrets.key-vault-uri}
 *       (variable ORG_KEY_VAULT_URI), lu avec l'identité managée (lecture seule) ; créé une seule fois au déploiement
 *       par scripts/azure/keyvault-key.sh ;</li>
 *   <li>sinon : aucun chiffrement (avertissement au démarrage), pour les exécutions locales.</li>
 * </ol>
 * Une valeur sans préfixe (ancien mot de passe en clair) est rendue telle quelle par {@link #decrypt(String)}.
 * <p>
 * Utilisé par {@code AdminEntryService} (enregistrement / affichage des mots de passe), par l'historique et la
 * sauvegarde, et au démarrage par {@link PasswordEncryptionMigration}.
 */
@Service
public class PasswordCipher {

    /** Préfixe des valeurs chiffrées (le « v1 » permettrait de changer de format sans ambiguïté). */
    public static final String PREFIX = "enc:v1:";

    private static final Logger log = LoggerFactory.getLogger(PasswordCipher.class);
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    /** Délai minimal entre deux tentatives de lecture du coffre après un échec. */
    private static final long RETRY_DELAY_MS = 30_000;

    private final SecureRandom random = new SecureRandom();
    private final String configuredKey;
    private final String keyVaultUri;
    private final String secretName;
    private final String managedIdentityClientId;

    private volatile SecretKey key;
    private volatile boolean disabled;
    private long lastFailure;

    public PasswordCipher(@Value("${asso.secrets.password-key:}") String configuredKey,
                          @Value("${asso.secrets.key-vault-uri:}") String keyVaultUri,
                          @Value("${asso.secrets.password-key-secret:admin-passwords-key}") String secretName,
                          @Value("${asso.secrets.managed-identity-client-id:}") String managedIdentityClientId) {
        this.configuredKey = configuredKey == null ? "" : configuredKey.trim();
        this.keyVaultUri = keyVaultUri == null ? "" : keyVaultUri.trim();
        this.secretName = secretName == null || secretName.isBlank() ? "admin-passwords-key" : secretName.trim();
        this.managedIdentityClientId = managedIdentityClientId == null ? "" : managedIdentityClientId.trim();
    }

    /** Vrai si la clé est disponible (les mots de passe sont alors chiffrés). */
    public boolean available() {
        return loadKey() != null;
    }

    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    /**
     * Chiffre une valeur (null → null). Sans source de clé configurée, la valeur est rendue en clair ; si le coffre
     * est configuré mais injoignable, l'enregistrement est refusé plutôt que de stocker le mot de passe en clair.
     */
    public String encrypt(String plain) {
        if (plain == null) {
            return null;
        }
        SecretKey k = loadKey();
        if (k == null) {
            if (disabled) {
                return plain;
            }
            throw unavailable();
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, k, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return PREFIX + Base64.getEncoder().encodeToString(
                    ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Chiffrement du mot de passe impossible", e);
        }
    }

    /**
     * Chiffre une valeur qui ne doit jamais être enregistrée en clair (comptabilité) : sans clé — aucune source
     * configurée, ou coffre momentanément injoignable —, l'enregistrement est refusé par un message affichable.
     */
    public String encryptRequired(String plain) {
        if (plain == null) {
            return null;
        }
        requireKey();
        return encrypt(plain);
    }

    /** Refuse, par un message affichable, quand aucune clé n'est disponible (voir {@link #encryptRequired}). */
    public void requireKey() {
        if (loadKey() == null) {
            throw disabled ? new IllegalArgumentException("Aucune clé de chiffrement n'est configurée sur ce serveur "
                    + "(ORG_PASSWORD_KEY ou ORG_KEY_VAULT_URI) : ces données confidentielles ne peuvent pas y être enregistrées.")
                    : unavailable();
        }
    }

    /** Chiffre la valeur sauf si elle l'est déjà (reprise des anciennes valeurs, idempotente). */
    public String encryptIfNeeded(String value) {
        return value == null || isEncrypted(value) ? value : encrypt(value);
    }

    /**
     * Déchiffre une valeur (null → null). Une valeur sans préfixe (ancien mot de passe en clair) est rendue telle
     * quelle. Valeur altérée ou chiffrée avec une autre clé : {@link IllegalStateException} ; clé indisponible ou
     * aucune clé configurée : {@link IllegalArgumentException} (message affichable).
     */
    public String decrypt(String value) {
        if (!isEncrypted(value)) {
            return value;
        }
        SecretKey k = loadKey();
        if (k == null) {
            if (disabled) {
                throw new IllegalArgumentException("Ce mot de passe est chiffré, mais aucune clé de chiffrement n'est "
                        + "configurée sur ce serveur (ORG_PASSWORD_KEY ou ORG_KEY_VAULT_URI).");
            }
            throw unavailable();
        }
        try {
            byte[] data = Base64.getDecoder().decode(value.substring(PREFIX.length()));
            if (data.length < IV_BYTES + TAG_BITS / 8) {
                throw new IllegalStateException("Mot de passe chiffré invalide");
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(TAG_BITS, data, 0, IV_BYTES));
            return new String(cipher.doFinal(data, IV_BYTES, data.length - IV_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Mot de passe chiffré illisible (clé différente ou valeur altérée)", e);
        }
    }

    /** Comme {@link #decrypt(String)}, mais null (et un message dans le journal) si la valeur ne peut être lue. */
    public String decryptOrNull(String value) {
        try {
            return decrypt(value);
        } catch (RuntimeException e) {
            log.error("Mot de passe « Administratif » illisible : {}", e.getMessage());
            return null;
        }
    }

    private IllegalArgumentException unavailable() {
        return new IllegalArgumentException("Clé de chiffrement des mots de passe indisponible (Azure Key Vault) : "
                + "réessayez dans quelques minutes.");
    }

    /**
     * Clé de chiffrement, chargée au premier appel (voir l'ordre des sources dans la documentation de la classe).
     * Renvoie null si aucune source n'est configurée ({@code disabled}) ou si le coffre est momentanément injoignable
     * (nouvel essai au plus tôt après {@link #RETRY_DELAY_MS}).
     */
    private SecretKey loadKey() {
        SecretKey k = key;
        if (k != null || disabled) {
            return k;
        }
        synchronized (this) {
            if (key != null || disabled) {
                return key;
            }
            if (!configuredKey.isEmpty()) {
                key = toKey(configuredKey, "asso.secrets.password-key (ORG_PASSWORD_KEY)");
                log.info("Mots de passe « Administratif » chiffrés avec la clé fournie par ORG_PASSWORD_KEY");
                return key;
            }
            if (keyVaultUri.isEmpty()) {
                disabled = true;
                log.warn("AUCUNE clé de chiffrement configurée (ORG_PASSWORD_KEY ou ORG_KEY_VAULT_URI) : les mots de "
                        + "passe de l'onglet « Administratif » sont enregistrés EN CLAIR. À réserver au développement local.");
                return null;
            }
            if (lastFailure != 0 && System.currentTimeMillis() - lastFailure < RETRY_DELAY_MS) {
                return null;
            }
            try {
                key = toKey(readVaultSecret(), "secret " + secretName + " du coffre " + keyVaultUri);
                lastFailure = 0;
                log.info("Clé de chiffrement des mots de passe lue dans Azure Key Vault ({}, secret {})", keyVaultUri, secretName);
                return key;
            } catch (RuntimeException e) {
                lastFailure = System.currentTimeMillis();
                log.error("Lecture de la clé de chiffrement dans Azure Key Vault impossible ({}, secret {}) : {}",
                        keyVaultUri, secretName, e.getMessage());
                return null;
            }
        }
    }

    /** Lecture de la clé dans le coffre (l'application n'a pas le droit de la créer ni de la modifier). */
    private String readVaultSecret() {
        DefaultAzureCredentialBuilder credential = new DefaultAzureCredentialBuilder();
        if (!managedIdentityClientId.isEmpty()) {
            credential.managedIdentityClientId(managedIdentityClientId);
        }
        SecretClient client = new SecretClientBuilder()
                .vaultUrl(keyVaultUri)
                .credential(credential.build())
                .buildClient();
        try {
            return client.getSecret(secretName).getValue();
        } catch (ResourceNotFoundException e) {
            throw new IllegalStateException("secret " + secretName + " absent du coffre : relancez scripts/azure/deploy.sh "
                    + "(scripts/azure/keyvault-key.sh crée la clé)", e);
        }
    }

    private static SecretKey toKey(String base64, String source) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Clé de chiffrement invalide (" + source + ") : Base64 attendu", e);
        }
        if (bytes.length != KEY_BYTES) {
            throw new IllegalStateException("Clé de chiffrement invalide (" + source + ") : 32 octets attendus, "
                    + bytes.length + " reçus");
        }
        return new SecretKeySpec(bytes, "AES");
    }
}
