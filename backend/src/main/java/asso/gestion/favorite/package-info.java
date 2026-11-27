/**
 * Favoris personnels : l'étoile que chacun pose sur une tâche du planning, un événement, un élément « À faire », une
 * entrée de l'onglet Administratif, une page de Notes, un compte rendu, un article du stock ou un sondage, et le bloc
 * « Favoris » de l'Accueil qui les rassemble ({@link asso.gestion.favorite.FavoriteService}, table
 * {@code favorites}, routes {@code /api/me/favorites}). Les favoris des photos restent ceux de la galerie
 * ({@code photo_favorites}).
 *
 * <p>Ce sont des préférences personnelles : personne d'autre ne les voit (pas même les administrateurs, rien en « Vue
 * comme une personne »), elles n'entrent pas dans l'Historique, et se posent aussi sur une saison terminée et en
 * consultation seule. Elles font partie de la sauvegarde.
 *
 * <p>Le serveur ne rend sur un élément que ce que son écran montre déjà à tout membre (libellé, date, état) ; un type
 * dont l'onglet est masqué sur ordinateur et sur smartphone ne sort pas par le bloc, sauf pour les administrateurs.
 *
 * <p><b>Tout nouveau type d'élément favori s'ajoute à {@code FavoriteService.Kind}</b> (identifiant, table, onglet,
 * colonnes montrées, colonne de la saison), puis à l'interface ({@code favorites.service.ts}).
 */
package asso.gestion.favorite;
