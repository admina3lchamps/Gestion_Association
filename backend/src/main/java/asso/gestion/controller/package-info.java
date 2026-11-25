/**
 * Contrôleurs REST du planning et traitement commun des erreurs.
 * <ul>
 *   <li>{@link asso.gestion.controller.PlanningController} : tableau de bord d'une saison, saisons, événements,
 *       tâches, membres, présences et historique ({@code /api/...}) ;</li>
 *   <li>{@link asso.gestion.controller.EventTemplates} : tâches créées automatiquement avec un nouvel événement ;</li>
 *   <li>{@link asso.gestion.controller.ApiExceptionHandler} : exceptions → réponses JSON {@code {"message": …}}
 *       (400 pour une saisie invalide, 409 pour un conflit).</li>
 * </ul>
 * Les autres fonctions ont leurs contrôleurs dans leur propre paquet (admin, comment, todo, mail…).
 */
package asso.gestion.controller;
