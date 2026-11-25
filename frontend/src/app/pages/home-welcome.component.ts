import { ChangeDetectionStrategy, ChangeDetectorRef, Component, Input, NgZone, OnChanges, OnDestroy, inject } from '@angular/core';
import { WelcomeService } from '../services/welcome.service';

/** Rythme de l'écriture : une lettre toutes les 50 ms, un temps d'arrêt après une phrase, 2,5 s au plus pour le tout. */
const LETTER_MS = 50;
const SENTENCE_PAUSE_MS = 250;
const MAX_TOTAL_MS = 2500;
/** Délai minimal entre deux affichages : un texte long avance alors par petits groupes de lettres */
const MIN_STEP_MS = 16;

/** Découpe en caractères tels qu'ils sont lus (une lettre accentuée ou un émoji composé ne sont jamais coupés). */
function letters(text: string): string[] {
  const Segmenter = (Intl as Partial<typeof Intl>).Segmenter;
  return Segmenter ? Array.from(new Segmenter('fr', { granularity: 'grapheme' }).segment(text), (s) => s.segment) : Array.from(text);
}

/** Moment (ms depuis le début) où chaque caractère apparaît. */
function timeline(chars: string[]): number[] {
  let t = 0;
  const times = chars.map((_, i) => {
    const newSentence = i >= 2 && /\s/.test(chars[i - 1]) && /[.!?…]/.test(chars[i - 2]);
    t += LETTER_MS + (newSentence ? SENTENCE_PAUSE_MS : 0);
    return t;
  });
  const scale = t > MAX_TOTAL_MS ? MAX_TOTAL_MS / t : 1;
  return times.map((x) => x * scale);
}

/**
 * Titre de l'Accueil : message d'accueil écrit lettre après lettre à l'ouverture de l'application, posé sur
 * `<h2 class="page-title home-greeting" app-home-welcome [text]="…" [account]="…">`.
 *  - Le titre contient dès le départ le texte entier : la partie pas encore écrite est invisible mais occupe sa place
 *    (`.tw-rest`, styles « Accueil : message d'accueil » de redesign.css) ; les retours à la ligne sont donc ceux du
 *    texte complet et rien ne bouge dessous pendant l'écriture.
 *  - Lecteurs d'écran : le titre contient le texte complet, lu une seule fois (`visually-hidden` : du vrai texte, car
 *    certains lecteurs d'écran ignorent `aria-label` sur un titre) ; la partie animée leur est masquée.
 *  - L'avancement est tenu par `WelcomeService` (une écriture par ouverture de l'application ; au retour sur
 *    l'Accueil, le texte est affiché entier). « Réduire les animations » : texte affiché d'un coup, sans curseur.
 *  - L'écriture attend tant que l'Accueil n'est pas visible : onglet caché, fenêtre ouverte par-dessus (message du
 *    bureau, « Mes tâches à venir » à l'ouverture). Aucun minuteur ne tourne pendant cette attente ni après la fin.
 *  - Le temps d'écriture ne part qu'à la première image affichée : un démarrage chargé ne mange pas les premières
 *    lettres (un nom long s'écrit à une lettre toutes les 27 ms).
 *  - Le minuteur tourne hors d'Angular : chaque lettre ne rafraîchit que ce titre (`detectChanges`), pas l'application.
 */
@Component({
  selector: 'h2[app-home-welcome]',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: {
    '[attr.aria-hidden]': "text ? null : 'true'"
  },
  template: `<span class="visually-hidden">{{ text }}</span><span class="tw" [class.typing]="typing" aria-hidden="true"><span class="tw-typed">{{ typed }}</span><span class="tw-rest">{{ rest }}</span></span>`
})
export class HomeWelcomeComponent implements OnChanges, OnDestroy {
  /** Texte à écrire ; vide tant qu'il n'est pas connu (le titre garde alors la hauteur d'une ligne) */
  @Input() text = '';
  /** Compte affiché : le texte est écrit de nouveau quand on passe à un autre compte */
  @Input() account?: string;

  /** Partie déjà écrite, et suite du texte (invisible, elle réserve sa place) */
  protected typed = '';
  protected rest = '\u00a0';
  /** Écriture en cours : curseur affiché */
  protected typing = false;

  private readonly welcome = inject(WelcomeService);
  private readonly zone = inject(NgZone);
  private readonly cdr = inject(ChangeDetectorRef);
  private chars: string[] = [];
  private times: number[] = [];
  private timer?: ReturnType<typeof setTimeout>;
  /** Image attendue pour commencer l'écriture (requestAnimationFrame) */
  private frame?: number;
  /** L'écriture attend (onglet caché ou fenêtre ouverte) */
  private waiting = false;
  private observer?: MutationObserver;

  ngOnChanges(): void {
    this.stop();
    this.chars = letters(this.text);
    if (this.chars.length === 0) {
      this.show(0);
      return;
    }
    this.welcome.begin(this.text, this.account);
    if (window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) {
      this.welcome.finish();
    }
    if (this.welcome.finished) {
      this.show(this.chars.length);
      return;
    }
    this.times = timeline(this.chars);
    this.typing = true;
    this.show(0);
    this.watch();
    this.zone.runOutsideAngular(() => (this.frame = requestAnimationFrame(this.start)));
  }

  ngOnDestroy(): void {
    this.stop();
  }

  /** Affiche les `count` premiers caractères. */
  private show(count: number): void {
    this.typed = this.chars.slice(0, count).join('');
    this.rest = this.chars.length ? this.chars.slice(count).join('') : '\u00a0';
  }

  /** Affiche ce qui doit être écrit à cet instant, puis programme la lettre suivante ; s'arrête à la fin du texte. */
  private step(): void {
    this.timer = undefined;
    this.waiting = this.hiddenFromView();
    if (this.waiting) {
      this.welcome.pause();
    } else {
      this.welcome.run();
    }
    const time = this.welcome.time;
    const total = this.chars.length;
    let count = 0;
    while (count < total && this.times[count] <= time) {
      count++;
    }
    this.show(count);
    if (count === total) {
      this.typing = false;
      this.welcome.finish();
      this.stop();
    } else if (!this.waiting) {
      const delay = Math.max(MIN_STEP_MS, this.times[count] - time);
      this.zone.runOutsideAngular(() => (this.timer = setTimeout(this.tick, delay)));
    }
  }

  /** Première image affichée avec le titre : l'écriture commence (ou continue, au retour sur l'Accueil). */
  private readonly start = (): void => {
    this.frame = undefined;
    clearTimeout(this.timer);
    this.tick();
  };

  /** Lettre suivante, ou reprise après une attente : seul ce titre est rafraîchi. */
  private readonly tick = (): void => {
    this.step();
    this.cdr.detectChanges();
  };

  /** L'Accueil n'est pas sous les yeux : onglet caché, ou fenêtre ouverte par-dessus. */
  private hiddenFromView(): boolean {
    return document.hidden || !!document.querySelector('.modal-backdrop');
  }

  /** Onglet caché ou réaffiché, fenêtre ouverte ou fermée : l'écriture s'arrête ou reprend. */
  private readonly onViewChange = (): void => {
    if (this.typing && this.hiddenFromView() !== this.waiting) {
      clearTimeout(this.timer);
      this.tick();
    }
  };

  /** Pendant l'écriture seulement : suit l'onglet (caché ou non) et l'ouverture des fenêtres de l'application. */
  private watch(): void {
    this.zone.runOutsideAngular(() => {
      document.addEventListener('visibilitychange', this.onViewChange);
      this.observer = new MutationObserver(this.onViewChange);
      this.observer.observe(document.body, { childList: true, subtree: true });
    });
  }

  private stop(): void {
    if (this.frame !== undefined) {
      cancelAnimationFrame(this.frame);
      this.frame = undefined;
    }
    clearTimeout(this.timer);
    this.timer = undefined;
    document.removeEventListener('visibilitychange', this.onViewChange);
    this.observer?.disconnect();
    this.observer = undefined;
  }
}
