/**
 * « Mes tâches » et lien entre comptes Microsoft 365 et membres de l'association.
 * <p>
 * Les responsables des tâches sont des noms de membres : pour retrouver « ses » tâches, chaque compte est relié à un
 * membre — deviné à partir du nom, ou fixé par un administrateur (table {@code user_member_links}). L'utilisateur ne
 * choisit pas lui-même : l'ancien choix « Je suis : … » a été retiré (ses liens déjà enregistrés restent valables). {@link asso.gestion.mytasks.MyTasksService} calcule ce lien (aussi utilisé
 * par le mail récapitulatif) ; {@link asso.gestion.mytasks.MyTasksController} ({@code /api/me/tasks}) sert la
 * fenêtre « Mes tâches » ; {@link asso.gestion.mytasks.MemberLinkAdminController} ({@code /api/member-links},
 * administrateurs) gère Administration › Comptes.
 */
package asso.gestion.mytasks;
