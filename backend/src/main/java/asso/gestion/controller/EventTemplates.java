package asso.gestion.controller;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/**
 * Tâches créées automatiquement avec un nouvel événement. Décalages par rapport au Jour J (comme dans le classeur
 * d'origine) ; responsables « À définir », sauf le Jour J (« All »).
 * Utilisé par {@code PlanningService} à la création d'un événement.
 */
public final class EventTemplates {

    public record TemplateTask(String description, int offsetValue, String offsetUnit, String responsible, boolean dayJ, String category) {

        TemplateTask(String description, int offsetValue, String offsetUnit, String category) {
            this(description, offsetValue, offsetUnit, null, false, category);
        }
    }

    private static final String PREPARATION = "Préparation";
    private static final String COMMUNICATION = "Communication";
    private static final String FINANCES = "Finances";

    public enum Template { REUNION, EVENEMENT, AUCUN }

    private EventTemplates() {
    }

    /** Modèle demandé ; à défaut, « réunion » dans le nom → réunion, sinon événement. */
    public static Template resolve(String template, String eventName) {
        if (template != null && !template.isBlank()) {
            return switch (template.trim().toLowerCase(Locale.ROOT)) {
                case "reunion", "réunion" -> Template.REUNION;
                case "evenement", "événement" -> Template.EVENEMENT;
                case "aucun" -> Template.AUCUN;
                default -> throw new IllegalArgumentException("Modèle de tâches inconnu : " + template);
            };
        }
        String name = Normalizer.normalize(eventName == null ? "" : eventName, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
        return name.contains("reunion") ? Template.REUNION : Template.EVENEMENT;
    }

    /** Tâches du modèle pour un événement (la tâche « Jour J » porte le nom de l'événement). */
    public static List<TemplateTask> tasks(Template template, String eventName) {
        String dayJ = "★ JOUR J - " + eventName;
        return switch (template) {
            case REUNION -> List.of(
                    new TemplateTask("Réservation salle", -5, "semaines", PREPARATION),
                    new TemplateTask(dayJ, 0, "jours", "All", true, null),
                    new TemplateTask("Compte rendu", 1, "semaines", null));
            case EVENEMENT -> List.of(
                    new TemplateTask("Réservation salle", -5, "semaines", PREPARATION),
                    new TemplateTask("Création flyer", -4, "semaines", COMMUNICATION),
                    new TemplateTask("Impression flyers", -3, "semaines", COMMUNICATION),
                    new TemplateTask("Vérifier monnaie fond de caisse", -3, "semaines", FINANCES),
                    new TemplateTask("Distribution flyers", -2, "semaines", COMMUNICATION),
                    new TemplateTask("Commander la monnaie", -2, "semaines", FINANCES),
                    new TemplateTask("Préparer caisses entrée + buvette", -1, "semaines", FINANCES),
                    new TemplateTask(dayJ, 0, "jours", "All", true, null),
                    new TemplateTask("Faire bilan financier", 1, "semaines", FINANCES),
                    new TemplateTask("Déposer espèces à la banque", 2, "semaines", FINANCES),
                    new TemplateTask("Déposer chèques à la banque", 2, "semaines", FINANCES));
            case AUCUN -> List.of();
        };
    }
}
