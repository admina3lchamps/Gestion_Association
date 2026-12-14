/**
 * Membres de l'association : ce qu'un administrateur fait d'un membre qui part ou change de rôle (Administration ›
 * Comptes, « Membres »), sans rien perdre de ce dont il avait la charge.
 * <p>
 * Un membre est une ligne de {@code members} par saison ({@link asso.gestion.model.Member}) ; tâches, événements et
 * « À faire » désignent leur responsable par son <b>nom</b> ({@link asso.gestion.member.MemberNames} : comparaison
 * sans la casse ni les espaces de bord, en Java). Ajout, renommage, présences et retrait d'un participant
 * supplémentaire restent à {@code PlanningService} (bureau) ; le bureau ne retire plus un membre.
 * <ul>
 *   <li><b>Personne</b> ({@code members.person_id}, V63) : la même d'une saison à l'autre, quel que soit son nom ;
 *       identité effective {@code COALESCE(person_id, id)}, lue par {@link asso.gestion.member.MemberIdentity} seul.
 *       Nouveau membre (ajout par le bureau, nouvel arrivant d'un remplacement) : {@code person_id = id} ; saison
 *       suivante : l'identité est recopiée, avec le poste au bureau ({@code members.bureau},
 *       {@code members.bureau_function}). Jamais de rapprochement de deux lignes par leur nom.</li>
 *   <li><b>Responsable choisi dans une liste</b> (tâche, événement, « À faire », référent de l'Administratif et de la
 *       fête ; V67) : enregistré avec la personne du membre choisi, dont le nom découle
 *       ({@link asso.gestion.member.ResponsiblePersons} : membre de la saison de l'élément, sinon 400 ; un nom seul n'est
 *       jamais rapproché d'un membre). Les responsables d'avant V67 sont convertis une seule fois, par le nom exact d'un
 *       unique membre de la même saison ({@link asso.gestion.member.ResponsiblePersonConversion}).</li>
 *   <li><b>Désactivé</b> ({@code members.inactive}, V50) : il garde tout — tâches, événements, « À faire », présences
 *       passées, compte relié — mais ne se désigne plus ({@link asso.gestion.member.InactiveMembers}, appliqué par le
 *       serveur partout où un responsable se choisit), ne compte plus dans les présences, ne se modifie plus dans
 *       Présences et n'est pas recopié dans la saison suivante.</li>
 *   <li><b>Quatre actions des administrateurs</b> ({@link asso.gestion.member.MemberAdminService},
 *       {@code /api/admin/members}, règle de {@code SecurityConfig}) sur un membre de la saison d'aujourd'hui :
 *       désactiver ou réactiver ; <b>transférer</b> ce dont il a la charge — tâches de la saison faites ou non,
 *       événements dont il est responsable global, « À faire » non faits — à un autre membre actif, tout ou rien ;
 *       le <b>remplacer</b> par un nouvel arrivant, qui prend sa place et sa charge (l'ancien est désactivé) ;
 *       le <b>supprimer</b> s'il n'a la charge de rien et aucune présence notée. Chacune est une seule action de
 *       l'Historique, annulable ; l'état est revérifié dans {@code changeLog.record}.</li>
 *   <li><b>Bureau</b> ({@code members.bureau}, {@code members.bureau_function}) : la composition du bureau et la
 *       fonction de chacun sont portées par les membres de la saison, réglées par les administrateurs
 *       ({@code PUT /api/admin/members/{id}/bureau}) dans toute saison modifiable — pas seulement celle d'aujourd'hui.
 *       Un membre désactivé n'entre pas au bureau, mais peut en sortir ; en sortir vide la fonction. Une seule action
 *       de l'Historique, que seul un administrateur annule (le bureau ne défait pas un changement de composition).
 *       Le droit de modifier la comptabilité passe par le compte relié à la personne du membre du bureau
 *       ({@code accounting.AccountingEditorsController}). Le Suivi du bureau lit la composition sans donnée de compte
 *       ({@link asso.gestion.member.BureauTeamController}). Les anciennes fonctions des fiches adhérents (rôle
 *       « Bureau ») ne comptent plus : elles se lisent en rappel, que les administrateurs masquent (réglage
 *       {@code bureau_legacy_dismissed}) ; aucun rapprochement entre adhérent et membre.</li>
 * </ul>
 * Ce qui ne change pas : un membre désactivé reste relié à son compte (« Mes tâches », récapitulatif) tant qu'il a une
 * charge ; un « À faire » fait garde le nom de qui l'a fait ; rien n'est écrit dans une autre saison.
 */
package asso.gestion.member;
