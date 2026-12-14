/**
 * Onglet « CR » : liens vers les comptes rendus de réunion (SharePoint, OneDrive…), rangés par saison.
 * Lecture par tous les membres, ajout / modification / suppression par le bureau
 * ({@link asso.gestion.cr.CrLinkController}, table {@code cr_links}, écritures enregistrées dans l'historique).
 * Le bureau épingle un compte rendu, un seul à la fois ({@link asso.gestion.cr.CrPinController}, tables {@code cr_pins}
 * et {@code cr_pin_dismissals}) : en tête de la liste et en haut de l'Accueil de chacun, qui peut fermer le bandeau
 * pour lui ; il peut prévenir les membres (notification du téléphone et cloche du site).
 */
package asso.gestion.cr;
