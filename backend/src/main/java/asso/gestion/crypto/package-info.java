/**
 * Chiffrement des mots de passe de l'onglet « Administratif ».
 * <p>
 * {@link asso.gestion.crypto.PasswordCipher} chiffre en AES-256-GCM (valeur stockée {@code enc:v1:…}). La clé est
 * fournie par {@code ORG_PASSWORD_KEY} (développement, tests) ou lue dans Azure Key Vault avec l'identité managée de
 * l'application. L'application ne fait que <em>lire</em> ce secret : il est créé une seule fois par
 * {@code scripts/azure/keyvault-key.sh} lors du déploiement. Sans aucune clé configurée (poste de développement), les
 * mots de passe restent en clair, avec un avertissement au démarrage.
 * <p>
 * {@link asso.gestion.crypto.PasswordEncryptionMigration} chiffre au démarrage les anciennes valeurs en clair
 * (table {@code admin_accounts} et historique).
 */
package asso.gestion.crypto;
