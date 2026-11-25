/**
 * Règles métier du planning : saisons ({@link asso.gestion.service.SeasonService}), événements, tâches, membres et
 * présences ({@link asso.gestion.service.PlanningService}), couleurs des événements
 * ({@link asso.gestion.service.EventColors}).
 * <p>
 * Une saison terminée (et qui n'est pas la plus récente) est en consultation seule : toute écriture appelle d'abord
 * {@code SeasonService.requireEditable} ({@link asso.gestion.service.SeasonReadOnlyException} → 409).
 */
package asso.gestion.service;
