package asso.gestion.lock;

import java.time.Instant;
import java.util.Locale;

/**
 * Verrou temporaire d'une ligne en cours d'édition (fiche détaillée ouverte).
 *
 * @param type        type de ligne (task, event, member, admin, todo, adherent, festival_admin)
 * @param id          identifiant de la ligne
 * @param username    identifiant de connexion de la personne qui édite
 * @param displayName nom affiché (« Prénom Nom » de Microsoft 365)
 * @param expiresAt   expiration, repoussée tant que la fiche reste ouverte
 */
public record EditLock(String type, long id, String username, String displayName, Instant expiresAt) {

    /** Types de lignes verrouillables. */
    public enum Type {
        TASK, EVENT, MEMBER, ADMIN, TODO, ADHERENT,
        /** Fiche de l'Administratif de la fête (clé « festival_admin »). */
        FESTIVAL_ADMIN;

        public static Type parse(String value) {
            try {
                return valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Type de ligne inconnu : " + value);
            }
        }

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
}
