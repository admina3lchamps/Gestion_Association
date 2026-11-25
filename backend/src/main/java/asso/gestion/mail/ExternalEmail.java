package asso.gestion.mail;

import java.util.Locale;
import java.util.regex.Pattern;

/** Adresse mail externe (hors tenant Microsoft 365) à laquelle est envoyé le récapitulatif. */
public final class ExternalEmail {

    /** Longueur maximale d'une adresse mail (limite usuelle : 64 caractères avant « @ », 255 après). */
    public static final int MAX_LENGTH = 320;
    /**
     * Origine de l'adresse (colonne app_users.external_email_source) : la personne ou un administrateur
     * (« entra », écrit par AuthController : adresse reprise de Microsoft 365).
     */
    public static final String SOURCE_ADMIN = "admin";

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private ExternalEmail() {}

    /** Adresse hors du domaine du tenant (et de tout domaine *.onmicrosoft.com). */
    public static boolean isExternal(String email, String tenantDomain) {
        String value = email.toLowerCase(Locale.ROOT);
        String domain = tenantDomain == null ? "" : tenantDomain.toLowerCase(Locale.ROOT);
        return !value.endsWith(".onmicrosoft.com") && (domain.isEmpty() || !value.endsWith("@" + domain));
    }

    /**
     * Adresse saisie (utilisateur ou administrateur) : null si vide (adresse effacée), sinon adresse validée
     * et mise en minuscules ; {@link IllegalArgumentException} (message en français) si elle est invalide.
     */
    public static String validate(String email, String tenantDomain) {
        if (email == null || email.isBlank()) {
            return null;
        }
        String value = email.strip().toLowerCase(Locale.ROOT);
        if (value.length() > MAX_LENGTH || !EMAIL.matcher(value).matches()) {
            throw new IllegalArgumentException("Adresse mail invalide : " + email.strip());
        }
        if (!isExternal(value, tenantDomain)) {
            throw new IllegalArgumentException("Indiquez une adresse personnelle, pas celle du compte Microsoft 365 de l'association");
        }
        return value;
    }
}
