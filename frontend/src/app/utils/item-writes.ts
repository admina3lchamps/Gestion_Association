import { Subject } from 'rxjs';

/**
 * Une écriture vient de réussir sur des données que montrent les favoris (les huit types d'éléments, et ce dont leur
 * ligne dépend : événement d'une tâche, catégorie, saison en cours, annulation d'une modification). Émis par
 * l'intercepteur HTTP (`auth.interceptor.ts`) ; le bloc « Favoris » de l'Accueil, tant qu'il est affiché, relit alors
 * mes favoris — une seule lecture, pas une par ligne. Les écritures des favoris eux-mêmes n'en font pas partie : leur
 * réponse porte déjà la liste à jour.
 */
export const itemWritten = new Subject<void>();

const ITEM_URL = /^\/api\/(tasks|events|todos|admin-accounts|admin-categories|notes|cr-links|stocks|polls|seasons|changes|my-changes)(\/|\?|$)/;

/** Requête d'écriture (tout sauf GET) sur l'une de ces données. */
export function isItemWrite(method: string, url: string): boolean {
  return method !== 'GET' && ITEM_URL.test(url);
}

/**
 * Une écriture vient de réussir sur des données que suit l'Historique : le bouton « Annuler » de la barre du haut
 * (`services/undo.service.ts`) relit alors la dernière action annulable. L'adresse permet aussi de suivre les
 * changements des liaisons de comptes dans « Comptes et bureau ».
 */
export const dataWritten = new Subject<string>();

/**
 * Ce que l'Historique ne suit pas : préférences, messagerie, verrous, appareil, photos et documents, réglages, classeur
 * Excel de la comptabilité (demandé par POST, sans rien modifier) et son dépôt dans SharePoint (« Exporter
 * maintenant » : rien n'est modifié non plus — l'import d'une sauvegarde, sous `/api/backup` lui aussi, reste suivi),
 * journal des connexions échouées (un effacement n'y laisse qu'une mention).
 */
const UNTRACKED_URL = /^\/api\/(me|chat|locks|device|photos|sharepoint|settings|my-changes\/last|accounting\/export|backup\/accounting-export|admin\/sign-in-failures)(\/|\?|$)/;

/** Requête d'écriture (tout sauf GET) sur des données métier. */
export function isDataWrite(method: string, url: string): boolean {
  return method !== 'GET' && url.startsWith('/api/') && !UNTRACKED_URL.test(url);
}
