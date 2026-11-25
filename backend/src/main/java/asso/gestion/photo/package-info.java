/**
 * Galerie photos (Échanges › Photos) : les fichiers sont dans SharePoint ({@link asso.gestion.photo.PhotoStore},
 * au nom du membre connecté), l'application garde l'index (activité, saison, déposant, date, légende), les commentaires,
 * les réactions et les favoris personnels. Photos (JPEG, PNG, WebP) et vidéos (MP4, MOV, WebM, lues par plages
 * d'octets). Le navigateur ne charge jamais un fichier depuis SharePoint : vignettes et originaux sont relayés par les
 * routes {@code /api/photos/**}.
 *
 * <p>Le dossier des photos est un réglage des administrateurs ({@code SettingsService.photosFolder()}). La relecture de
 * SharePoint (bureau) classe les fichiers trouvés d'après les noms de leurs dossiers ({@code PhotoService.classify}).
 *
 * <p>Les écritures de la galerie n'entrent pas dans l'Historique (comme la messagerie) : annuler une ligne d'index sans
 * le fichier n'aurait pas de sens. Le filet de sécurité est SharePoint (historique des versions, corbeille).
 *
 * <p>Un refus de SharePoint ne sort jamais en HTTP 403 : {@code RefusalMonitorFilter} compterait ces refus et
 * alerterait les administrateurs pour un simple défaut de droits sur le dossier.
 */
package asso.gestion.photo;
