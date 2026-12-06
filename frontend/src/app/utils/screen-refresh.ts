import { Subject } from 'rxjs';

/**
 * Actualisation de l'écran affiché : l'utilisateur a tiré l'écran vers le bas (smartphone, tablette), ou choisi
 * « Actualiser » dans le menu du compte — utile quand une autre personne vient de modifier quelque chose.
 *
 * La coquille (`AppComponent.refreshNow`) relit ce qu'elle charge elle-même — tableau de bord, réglages, données de
 * l'écran tenues par un service — puis émet ce signal. **Tout composant ou service qui lit ses données lui-même à sa
 * création s'y abonne et les relit** (Accueil, Vue d'ensemble, cartes des réglages, explorateur de documents,
 * comptabilité chargée à la demande…), sans toucher à une saisie en cours : un brouillon modifié est gardé, un écran
 * dont une fenêtre est ouverte ne se relit pas. Rien n'est remis à zéro : ni filtre, ni recherche, ni ce qui est déplié.
 */
export const screenRefresh = new Subject<void>();

/**
 * Lectures (requêtes GET) en route, et lectures en échec depuis l'ouverture de l'application : sans réponse (réseau
 * coupé) ou en erreur sur le serveur (5xx)
 */
let reading = 0;
const failures = { network: 0, server: 0 };

/** Émis quand la dernière lecture en route se termine. */
export const readsIdle = new Subject<void>();

/** L'intercepteur HTTP (`auth.interceptor.ts`) signale chaque lecture : son départ, sa fin, et son échec (réseau ou serveur). */
export function readStarted(): void {
  reading++;
}

export function readEnded(): void {
  reading = Math.max(0, reading - 1);
  if (reading === 0) {
    readsIdle.next();
  }
}

export function readFailed(network: boolean): void {
  if (network) {
    failures.network++;
  } else {
    failures.server++;
  }
}

/**
 * Une lecture en échec va être retentée d'elle-même (explorateur de documents : second essai une seconde plus tard) :
 * cet échec n'est pas compté — le nouvel essai le sera s'il échoue aussi — et l'actualisation en cours attend l'essai.
 * À appeler dans le traitement de l'erreur ; rend la fonction à appeler une fois le nouvel essai parti, ou abandonné.
 */
export function readRetrying(network: boolean): () => void {
  const kind = network ? 'network' : 'server';
  failures[kind] = Math.max(0, failures[kind] - 1);
  reading++;
  let released = false;
  return () => {
    if (!released) {
      released = true;
      readEnded();
    }
  };
}

/** Nombre de lectures en route : à zéro, ce que l'actualisation a demandé est arrivé (ou a échoué). */
export function pendingReads(): number {
  return reading;
}

/** Compteurs des lectures en échec : s'ils ont bougé pendant une actualisation, elle n'est pas complète. */
export function failedReads(): { network: number; server: number } {
  return { ...failures };
}
