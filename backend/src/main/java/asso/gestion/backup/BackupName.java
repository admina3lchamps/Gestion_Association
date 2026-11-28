package asso.gestion.backup;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * Nom de la sauvegarde ({@code asso.backup.name}, variable {@code ORG_BACKUP_NAME}) : il donne l'identifiant de format
 * du fichier ({@link #format}, {@code <nom>-backup}, écrit à l'export et exigé à l'import), le nom du fichier
 * téléchargé ({@code <nom>-AAAAMMJJ-HHMM.json}) et celui des fichiers déposés dans SharePoint ({@link #filePrefix},
 * {@code <nom>-AAAA-MM-JJ.json}), donc de ceux que la purge retire. Vide ou absent : {@link #DEFAULT}.
 * <p>
 * Une installation garde le même nom toute sa vie : après un changement, les sauvegardes déjà faites ne s'importent
 * plus (autre format) et celles du dossier SharePoint ne sont plus purgées (autre préfixe).
 * <p>
 * Le nom entre dans des noms de fichiers : minuscules sans accent, chiffres et tirets seulement, 40 caractères au
 * plus, sans tiret au début. Une valeur invalide empêche le démarrage, comme pour {@code AppEnvironment} et
 * {@code SourceCode} : retomber en silence sur le nom par défaut ferait refuser les sauvegardes de l'installation et
 * laisserait ses fichiers s'accumuler sans purge. Au déploiement, la version en service reste alors en place.
 */
@Component
public class BackupName {

    /** Nom des sauvegardes d'une installation qui ne règle rien. */
    public static final String DEFAULT = "gestion-association";

    private static final Pattern VALID = Pattern.compile("[a-z0-9][a-z0-9-]{0,39}");

    private final String value;

    public BackupName(@Value("${asso.backup.name:}") String name) {
        String configured = name == null ? "" : name.strip();
        if (!configured.isEmpty() && !VALID.matcher(configured).matches()) {
            throw new IllegalStateException("ORG_BACKUP_NAME : « "
                    + (configured.length() > 200 ? configured.substring(0, 200) + "…" : configured)
                    + " » ne peut pas nommer les sauvegardes (attendu : minuscules sans accent, chiffres et tirets, sans tiret"
                    + " au début, 40 caractères au plus ; exemple : " + DEFAULT + ")");
        }
        this.value = configured.isEmpty() ? DEFAULT : configured;
    }

    /** Le nom (jamais vide). */
    public String value() {
        return value;
    }

    /** Identifiant du format (champ « format » du fichier), vérifié à l'import. */
    public String format() {
        return value + "-backup";
    }

    /**
     * Début du nom des fichiers déposés dans SharePoint. Le dev utilise la bibliothèque de la production : ses
     * fichiers portent un autre préfixe, pour ne jamais remplacer ni purger une sauvegarde de la production.
     */
    public String filePrefix(boolean dev) {
        return value + (dev ? "-dev-" : "-");
    }
}
