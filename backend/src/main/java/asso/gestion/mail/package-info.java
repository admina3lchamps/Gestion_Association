/**
 * Envoi de mails par Microsoft Graph, depuis la boîte de l'association.
 * <ul>
 *   <li>{@link asso.gestion.mail.MailSender} / {@link asso.gestion.mail.GraphMailSender} : envoi (jeton
 *       applicatif obtenu avec le certificat de l'application, permission Mail.Send) ;</li>
 *   <li>{@link asso.gestion.mail.MailEnvironmentGuard} : environnement de développement — aucun e-mail vers les
 *       membres (redirection vers une seule adresse, ou aucun envoi) ;</li>
 *   <li>{@link asso.gestion.mail.MailDigestService} : mail récapitulatif de chaque utilisateur (tâches, nouveaux
 *       commentaires, « À faire », messages), selon la fréquence qu'il a choisie
 *       ({@link asso.gestion.mail.NotificationController}) ;</li>
 *   <li>{@link asso.gestion.mail.BureauMailService} : mail du bureau à tous les membres, avec pièces jointes ;</li>
 *   <li>{@link asso.gestion.mail.AdminReportService} : rapport hebdomadaire d'utilisation aux administrateurs ;</li>
 *   <li>{@link asso.gestion.mail.MailDigestScheduler} : planification (récapitulatifs chaque jour à 7 h, rapport le
 *       lundi), sans effet si l'envoi est désactivé dans les paramètres.</li>
 * </ul>
 * Les adresses personnelles (hors Microsoft 365) sont dans {@code app_users.external_email}
 * ({@link asso.gestion.mail.ExternalEmail}).
 */
package asso.gestion.mail;
