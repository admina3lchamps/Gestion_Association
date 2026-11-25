package asso.gestion.settings;

import asso.gestion.config.Organization;
import asso.gestion.config.OrganizationLogo;
import asso.gestion.config.OrganizationStore;
import asso.gestion.history.ChangeLogService;
import asso.gestion.security.CurrentUserService;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Identité de l'association réglée par les administrateurs (Administration › Identité, « Identité de l'association ») :
 * nom complet, sigle, nom de l'application, année de création, texte d'accueil et logo. Chaque réglage passe devant la
 * configuration ({@code ORG_NAME}…) ; un champ vidé y retombe ({@link Organization}).
 * <p>
 * Textes : une ligne, longueur bornée, jamais interprétés comme du HTML (ils sont échappés là où ils sont affichés).
 * Logo : voir {@link OrganizationLogo} (PNG ou JPEG reconnus par leur signature, ré-encodés par le serveur).
 * Chaque changement est mentionné dans l'Historique — champs touchés, sans leur contenu ; une mention ne s'annule
 * pas — et s'applique tout de suite.
 */
@Service
public class OrganizationSettingsService {

    /** Champs modifiables ; absent (null) = inchangé, vide = retour à la configuration. */
    public record Payload(String name, String shortName, String appName, String since, String welcome, Boolean sinceHidden) {}

    /** Réglages des administrateurs tels qu'enregistrés (vide : pas de réglage). */
    public record CustomTexts(String name, String shortName, String appName, String since, boolean sinceHidden, String welcome) {}

    /**
     * Ce que montre le formulaire : les réglages des administrateurs, les valeurs de la configuration (celles d'un
     * champ laissé vide) et le numéro du logo choisi (0 : logo d'origine).
     */
    public record Identity(CustomTexts custom, Organization.Configured configured, long logoVersion) {}

    /** Réponse d'une modification : le formulaire à jour, et les réglages communs que l'interface applique aussitôt. */
    public record Result(Identity identity, SettingsService.Settings settings) {}

    private final Organization organization;
    private final OrganizationStore store;
    private final SettingsService settings;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;

    public OrganizationSettingsService(Organization organization, OrganizationStore store, SettingsService settings,
                                       ChangeLogService changeLog, CurrentUserService currentUser) {
        this.organization = organization;
        this.store = store;
        this.settings = settings;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
    }

    public Identity identity() {
        organization.refresh();
        Organization.Custom custom = organization.custom();
        return new Identity(new CustomTexts(custom.name(), custom.shortName(), custom.appName(), custom.since(), custom.sinceHidden(),
                custom.welcome()), organization.configured(), custom.logoVersion());
    }

    /** Enregistre les champs présents, tous validés avant la première écriture (une demande refusée ne change rien). */
    public Result update(Payload payload) {
        if (payload == null) {
            throw new IllegalArgumentException("Identité de l'association : aucune valeur reçue");
        }
        organization.refresh();
        Organization.Custom before = organization.custom();
        Map<String, String> values = new LinkedHashMap<>();
        List<String> changed = new ArrayList<>();
        text(values, changed, OrganizationStore.NAME, payload.name(), before.name(), Organization.MAX_NAME, "Nom complet", "nom");
        text(values, changed, OrganizationStore.SHORT_NAME, payload.shortName(), before.shortName(), Organization.MAX_SHORT_NAME, "Sigle", "sigle");
        text(values, changed, OrganizationStore.APP_NAME, payload.appName(), before.appName(), Organization.MAX_APP_NAME,
                "Nom de l'application", "nom de l'application");
        if (payload.since() != null) {
            String since = Organization.line(payload.since());
            if (!since.isEmpty() && !Organization.isYear(since)) {
                throw new IllegalArgumentException("Année de création : une année sur quatre chiffres (ex. 1986), ou rien");
            }
            if (!since.equals(before.since())) {
                values.put(OrganizationStore.SINCE, since);
                changed.add("année de création");
            }
        }
        if (payload.sinceHidden() != null && payload.sinceHidden() != before.sinceHidden()) {
            values.put(OrganizationStore.SINCE_HIDDEN, payload.sinceHidden() ? "true" : "");
            if (!changed.contains("année de création")) {
                changed.add("année de création");
            }
        }
        text(values, changed, OrganizationStore.WELCOME, payload.welcome(), before.welcome(), Organization.MAX_WELCOME,
                "Texte d'accueil", "texte d'accueil");
        if (!values.isEmpty()) {
            store.write(values);
            organization.refresh();
            changeLog.note("Identité de l'association : " + String.join(", ", changed));
        }
        return result();
    }

    /** Remplace le logo par l'image reçue (décodée et ré-encodée : {@link OrganizationLogo#normalize}). */
    public Result uploadLogo(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Logo : aucune image reçue");
        }
        if (file.getSize() > OrganizationLogo.MAX_BYTES) {
            throw new IllegalArgumentException("Logo : image de 1 Mo au plus");
        }
        OrganizationLogo.Image image;
        try {
            image = OrganizationLogo.normalize(file.getBytes());
        } catch (IOException e) {
            throw new IllegalArgumentException("Logo : l'image n'a pas pu être lue", e);
        }
        store.saveLogo(image, currentUser.current().username());
        organization.refresh();
        changeLog.note("Logo de l'association remplacé");
        return result();
    }

    /** Retour au logo d'origine de l'application. */
    public Result removeLogo() {
        if (store.deleteLogo()) {
            organization.refresh();
            changeLog.note("Logo d'origine rétabli");
        }
        return result();
    }

    private Result result() {
        return new Result(identity(), settings.get());
    }

    /** Valide un texte reçu (une ligne, longueur bornée) et le retient s'il diffère du réglage en vigueur. */
    private static void text(Map<String, String> values, List<String> changed, String key, String received, String current, int max,
                             String label, String historyLabel) {
        if (received == null) {
            return;
        }
        String text = Organization.line(received);
        if (text.length() > max) {
            throw new IllegalArgumentException(label + " : " + max + " caractères au plus");
        }
        if (!text.equals(current)) {
            values.put(key, text);
            changed.add(historyLabel);
        }
    }
}
