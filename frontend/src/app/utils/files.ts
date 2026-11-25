/** Fonctions et constantes liées aux fichiers (SharePoint, pièces jointes), sans état. */

/**
 * Types acceptés par les champs « choisir un fichier » : en indiquant des types de documents,
 * Android ouvre le gestionnaire de fichiers plutôt que l'appareil photo, l'enregistreur ou la galerie.
 */
export const DOCUMENT_FILE_TYPES = 'application/*,text/*,.pdf,.doc,.docx,.xls,.xlsx,.ppt,.pptx,.odt,.ods,.odp,.txt,.csv,.zip';

/** Taille lisible en français : « 512 o », « 34 Ko », « 2,5 Mo ». */
export function formatFileSize(bytes: number): string {
  if (bytes < 1024) return bytes + ' o';
  if (bytes < 1024 * 1024) return Math.round(bytes / 1024) + ' Ko';
  return (bytes / 1024 / 1024).toFixed(1).replace('.', ',') + ' Mo';
}
