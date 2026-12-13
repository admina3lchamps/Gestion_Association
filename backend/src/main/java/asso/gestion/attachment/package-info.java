/**
 * Pièces jointes : ce qui est commun aux justificatifs de la comptabilité et aux fichiers joints aux tâches — types
 * acceptés, reconnus par le contenu ({@link asso.gestion.attachment.AttachmentType}), limites et dépôt dans le stockage
 * ({@link asso.gestion.attachment.AttachmentFiles}, sur {@link asso.gestion.accounting.ReceiptStore}).
 *
 * <p>Règles : le navigateur n'envoie jamais un identifiant du stockage, seulement celui d'une ligne d'index ; un
 * fichier est toujours servi en téléchargement ({@code Content-Disposition: attachment}, {@code nosniff}), avec un
 * type pris dans la liste fermée ; l'application ne supprime jamais un fichier indexé (retirer une pièce jointe n'en
 * retire que la ligne, qu'une annulation rétablit) ; un fichier déposé dont l'index n'a pas pu être écrit est retiré
 * du stockage, pour qu'aucun fichier n'y reste sans ligne.
 */
package asso.gestion.attachment;
