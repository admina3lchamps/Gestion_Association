/**
 * Types de pièces jointes acceptés (justificatifs de la comptabilité, fichiers des tâches) — la même liste que le
 * serveur (`AttachmentType`), qui reconnaît le type par le contenu et refuse tout le reste.
 *
 * `accept` ne porte que des types MIME, sans extension : l'application Android les passe tels quels au sélecteur de
 * fichiers du téléphone (une extension lui ferait proposer tous les fichiers), et propose l'appareil photo dès qu'un
 * type d'image y figure.
 */
export const ATTACHMENT_ACCEPT = [
  'image/*',
  'application/pdf',
  'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  'application/vnd.openxmlformats-officedocument.presentationml.presentation',
  'application/vnd.oasis.opendocument.text',
  'application/vnd.oasis.opendocument.spreadsheet',
  'text/plain'
].join(',');

/** Infobulle du bouton d'ajout. */
export const ATTACHMENT_HINT = 'Photo (appareil photo, galerie), PDF, document Word, Excel, PowerPoint, OpenDocument ou texte, 10\u00a0Mo au plus';

/** Taille maximale d'un fichier (identique au serveur). */
export const MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024;

/** Pièces jointes au plus par élément (identique au serveur). */
export const MAX_ATTACHMENTS = 5;

/** Photo : affichée par l'écran ; tout autre fichier s'enregistre sur l'appareil. */
export function isImageType(contentType: string): boolean {
  return contentType.startsWith('image/');
}
