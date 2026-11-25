/**
 * Commentaires multiples des tâches du planning, des éléments « À faire » et des entrées administratives.
 * <p>
 * {@link asso.gestion.comment.CommentService} lit et écrit la table {@code comments} (une colonne par type
 * d'élément commenté, voir {@code CommentService.Target}) ; {@link asso.gestion.comment.CommentController}
 * ({@code /api/comments}) vérifie les droits — mêmes droits que pour modifier l'élément commenté, et seuls l'auteur,
 * le bureau et les administrateurs modifient ou suppriment un commentaire — et enregistre l'historique.
 */
package asso.gestion.comment;
