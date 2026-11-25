/**
 * Verrous d'édition : quand une personne ouvre la fiche détaillée d'une ligne (tâche, événement, membre, entrée
 * administrative, « À faire », adhérent), les autres voient « En cours d'édition par … » et ne peuvent pas la modifier.
 * <p>
 * {@link asso.gestion.lock.EditLockService} garde les verrous <em>en mémoire</em> (une seule instance de
 * l'application) ; un verrou expire s'il n'est pas renouvelé (la fiche ouverte le renouvelle régulièrement).
 * {@link asso.gestion.lock.EditLockController} ({@code /api/locks}) les pose et les libère ; les services métier
 * appellent {@code checkNotLockedByOther} avant d'écrire ({@link asso.gestion.lock.EditLockedException} → 409).
 * <p>
 * Une ligne d'une saison terminée ne se verrouille pas ({@code SeasonReadOnlyException} → 409, sans {@code lockedBy}).
 */
package asso.gestion.lock;
