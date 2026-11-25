/**
 * Onglet « Administratif » : comptes en ligne, portails et contacts de l'association, communs à toutes les saisons.
 * <p>
 * {@link asso.gestion.admin.AdminEntryController} (API {@code /api/admin-accounts}) enregistre chaque écriture
 * dans l'historique et vérifie les verrous d'édition ; {@link asso.gestion.admin.AdminEntryService} applique les
 * droits : création par tout membre (qui devient propriétaire), modification par le propriétaire, le bureau ou un
 * administrateur, suppression par le bureau, changement de propriétaire par les administrateurs. Les mots de passe ne
 * sont lus et modifiés que par le bureau et les administrateurs, et sont chiffrés en base
 * ({@link asso.gestion.crypto.PasswordCipher}). L'entité JPA est {@link asso.gestion.model.AdminAccount} ;
 * {@link asso.gestion.admin.AdminEntryDto} est la forme envoyée à l'interface.
 * <p>
 * Catégories (sous-onglets Contacts, Administratif, IT, Gestion association…) : {@link
 * asso.gestion.admin.AdminCategoryController} (API {@code /api/admin-categories}, lecture par les membres, écritures
 * par le bureau) et {@link asso.gestion.admin.AdminCategoryService} (table admin_categories, migration V21).
 */
package asso.gestion.admin;
