package asso.gestion.member;

import java.util.Collection;
import java.util.Locale;
import java.util.Set;

/**
 * Nom d'un membre, tel qu'il se compare. Tâches, événements et « À faire » désignent leur responsable par son nom
 * (texte, pas une clé) : deux écritures du même nom — casse, espaces de bord — désignent la même personne. La
 * comparaison se fait toujours ici, en Java, jamais par {@code LOWER} en SQL (les lettres accentuées n'y ont pas la même
 * casse sur toutes les bases).
 */
public final class MemberNames {

    /** Ce qu'une liste de responsables propose en plus des membres : personne (« À définir »), ou tout le monde (« All ») */
    private static final Set<String> RESERVED = Set.of("à définir", "a definir", "all", "non attribué");
    /** Colonne {@code members.name} */
    private static final int MAX_LENGTH = 255;

    private MemberNames() {
    }

    /** Clé de comparaison : bords retirés, minuscules ; un nom absent n'a pas de clé (texte vide). */
    public static String key(String name) {
        return name == null ? "" : name.strip().toLowerCase(Locale.ROOT);
    }

    public static boolean same(String a, String b) {
        return key(a).equals(key(b));
    }

    /** Ce nom désigne déjà autre chose qu'une personne dans les listes de responsables. */
    public static boolean reserved(String name) {
        return RESERVED.contains(key(name));
    }

    /**
     * Nom à donner à un membre ou à un participant : obligatoire, qui désigne une personne, et porté une seule fois
     * dans la saison — deux lignes du même nom se partageraient les mêmes tâches, et retirer l'une viderait le planning
     * de l'autre.
     *
     * @param others noms que portent déjà les autres lignes de la saison (membres et participants)
     * @return le nom, bords retirés
     * @throws IllegalArgumentException le refus, à dire tel quel
     */
    public static String checked(String raw, Collection<String> others) {
        String name = raw == null ? "" : raw.strip();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Le nom est obligatoire");
        }
        if (name.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Nom trop long (" + MAX_LENGTH + " caractères au maximum)");
        }
        if (reserved(name)) {
            throw new IllegalArgumentException("« " + name + " » ne peut pas être un nom : les listes de responsables s'en servent déjà");
        }
        for (String other : others) {
            if (same(other, name)) {
                throw new IllegalArgumentException("« " + other + " » figure déjà parmi les membres et les participants de la saison");
            }
        }
        return name;
    }
}
