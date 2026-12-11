/**
 * « Mes tâches » et lien entre comptes Microsoft 365 et membres de l'association.
 * <p>
 * Les responsables des tâches sont des noms de membres : pour retrouver « ses » tâches, chaque compte est relié par un
 * administrateur à une personne parmi les membres ({@code user_member_links.person_id}, identité
 * {@link asso.gestion.member.MemberIdentity}) — jamais par le nom ; sans ce lien, le compte n'est relié à aucun membre.
 * L'utilisateur ne choisit pas lui-même : l'ancien choix « Je suis : … » a été retiré.
 * {@link asso.gestion.mytasks.MyTasksService} lit ce lien (aussi utilisé par le récapitulatif, les notifications, les
 * images de profil, « Vue comme » et les sondages) ; {@link asso.gestion.mytasks.MyTasksController}
 * ({@code /api/me/tasks}) sert la fenêtre « Mes tâches » ; {@link asso.gestion.mytasks.MemberLinkAdminController}
 * ({@code /api/member-links}, administrateurs) gère Administration › Comptes ;
 * {@link asso.gestion.mytasks.MemberLinkConversion} convertit une fois les liens d'avant l'identifiant de personne.
 */
package asso.gestion.mytasks;
