import { Injectable, inject } from '@angular/core';
import { AppStateService } from './app-state.service';

/**
 * Message d'accueil en tête de l'Accueil (injecté sous le nom `welcome`), écrit lettre après lettre par
 * `HomeWelcomeComponent` :
 *  - `text` : le texte fourni par le serveur (`state.org.welcome`, réglage des administrateurs) ; à défaut
 *    « <nom de l'association>. Bienvenue ! » ; vide tant que les paramètres n'ont pas été lus ;
 *  - mémoire de l'écriture, gardée ici parce que l'Accueil est recréé à chaque retour sur l'écran : le texte est écrit
 *    une fois par ouverture de l'application, puis affiché entier ; il est écrit de nouveau s'il change (réglage) ou
 *    si l'on passe à un autre compte de l'appareil. Rien n'est mémorisé d'une ouverture à l'autre.
 *
 * L'avancement est un temps d'écriture (`time`), pas un nombre de lettres : il continue de s'écouler si l'on quitte
 * l'Accueil pendant l'écriture (au retour, le texte est entier) et ne s'arrête que sur `pause()` (onglet caché,
 * fenêtre ouverte par-dessus l'Accueil).
 */
@Injectable({ providedIn: 'root' })
export class WelcomeService {
  private readonly state = inject(AppStateService);

  /** Texte en cours d'écriture ou déjà écrit */
  private written = '';
  /** Compte pour lequel il a été écrit */
  private account = '';
  /** Temps d'écriture cumulé avant la dernière reprise (ms) */
  private elapsed = 0;
  /** Moment de la dernière reprise (performance.now()) ; null : écriture pas commencée, en pause ou terminée */
  private since: number | null = null;
  /** Le texte a été écrit jusqu'au bout */
  finished = false;

  get text(): string {
    const org = this.state.org;
    const text = org.welcome?.trim() || (org.name ? `${org.name}. Bienvenue !` : '');
    // Espaces insécables de la ponctuation française : jamais de « ! » seul en début de ligne
    return text.replace(/ ([!?;:»])/g, '\u00a0$1').replace(/« /g, '«\u00a0');
  }

  /** Prépare l'écriture de `text` : elle repart du début si le texte a changé, ou le compte (une fois connu). */
  begin(text: string, account?: string): void {
    const otherAccount = !!account && !!this.account && account !== this.account;
    if (account) {
      this.account = account;
    }
    if (text !== this.written || otherAccount) {
      this.written = text;
      this.elapsed = 0;
      this.since = null;
      this.finished = false;
    }
  }

  /** Temps d'écriture écoulé (ms). */
  get time(): number {
    return this.elapsed + (this.since === null ? 0 : performance.now() - this.since);
  }

  run(): void {
    if (this.since === null && !this.finished) {
      this.since = performance.now();
    }
  }

  pause(): void {
    this.elapsed = this.time;
    this.since = null;
  }

  finish(): void {
    this.finished = true;
    this.since = null;
  }
}
