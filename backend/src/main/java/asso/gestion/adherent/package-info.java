/**
 * Onglet « Adhérents » : liste des adhérents de l'association et suivi de la cotisation annuelle, par saison
 * (table {@code adherents}, {@link asso.gestion.adherent.AdherentController}).
 * <p>
 * Lecture par tous les membres, mais seuls le bureau et les administrateurs voient les données personnelles
 * (email, téléphone) et la cotisation (payée, date, montant, commentaire) ; les autres membres ne voient que les
 * noms. Ajout, modification, suppression et changement de cotisation par le bureau (règle générale de
 * SecurityConfig), enregistrés dans l'Historique (annulables). Une saison terminée est en consultation seule.
 * <p>
 * La préparation de la saison suivante ({@code SeasonService.createNextSeason}) recopie les adhérents, cotisation
 * remise à « non payée ».
 */
package asso.gestion.adherent;
