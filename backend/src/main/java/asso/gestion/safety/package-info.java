/**
 * Sûreté : ce qu'un compte fait en série, et l'alerte aux administrateurs.
 * <ul>
 *   <li>{@link asso.gestion.safety.ActivityMonitor} : compteurs par compte conservés en base (table
 *       {@code member_activity}) — ils servent aux limites (sondages, pages de notes) et aux seuils d'alerte — et envoi
 *       d'un e-mail aux administrateurs, au plus un par compte, par signal et par heure, sans contenu saisi ;</li>
 *   <li>{@link asso.gestion.safety.HistoryWriteGuard} : hausse inhabituelle, suppressions et modifications en série
 *       des membres et du bureau, contrôlées dans la transaction de l'Historique, annulations comprises ;</li>
 *   <li>{@link asso.gestion.safety.RefusalMonitorFilter} : demandes refusées (403, 404 sur une écriture) ;</li>
 *   <li>{@link asso.gestion.safety.HiddenNavFilter} : une rubrique masquée par un administrateur refuse aussi les
 *       écritures par l'API.</li>
 * </ul>
 * Les plafonds refusent une action, sans bloquer le compte : l'arrêt d'urgence reste la lecture seule (Administration › Accès).
 */
package asso.gestion.safety;
