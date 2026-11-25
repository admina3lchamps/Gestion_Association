import { Injectable, inject } from '@angular/core';
import { AppStateService } from './app-state.service';

/**
 * Message d'accueil en tête de l'Accueil (injecté sous le nom `welcome`), dont les lettres arrivent en vague
 * (`HomeWelcomeComponent`) :
 *  - `text` : le texte fourni par le serveur (`state.org.welcome`, réglage des administrateurs) ; à défaut
 *    « <nom de l'association>. Bienvenue ! » ; vide tant que les paramètres n'ont pas été lus ;
 *  - mémoire de l'animation, gardée ici parce que l'Accueil est recréé à chaque retour sur l'écran : la vague est jouée
 *    une fois par ouverture de l'application, puis le texte est affiché entier ; elle est rejouée si le texte change
 *    (réglage) ou si l'on passe à un autre compte de l'appareil. Rien n'est mémorisé d'une ouverture à l'autre.
 */
@Injectable({ providedIn: 'root' })
export class WelcomeService {
  private readonly state = inject(AppStateService);

  /** Texte dont la vague est à jouer ou a été jouée */
  private played = '';
  /** Compte pour lequel elle l'a été */
  private account = '';
  /** La vague a été jouée jusqu'au bout (ou l'Accueil quitté en cours de route) : texte affiché entier */
  finished = false;

  get text(): string {
    const org = this.state.org;
    const text = org.welcome?.trim() || (org.name ? `${org.name}. Bienvenue !` : '');
    // Espaces insécables de la ponctuation française : jamais de « ! » seul en début de ligne
    return text.replace(/ ([!?;:»])/g, '\u00a0$1').replace(/« /g, '«\u00a0');
  }

  /** Prépare la vague de `text` : elle est à jouer si le texte a changé, ou le compte (une fois connu). */
  begin(text: string, account?: string): void {
    const otherAccount = !!account && !!this.account && account !== this.account;
    if (account) {
      this.account = account;
    }
    if (text !== this.played || otherAccount) {
      this.played = text;
      this.finished = false;
    }
  }

  finish(): void {
    this.finished = true;
  }
}
