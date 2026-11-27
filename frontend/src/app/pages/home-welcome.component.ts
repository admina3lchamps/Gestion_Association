import { ChangeDetectionStrategy, Component, ElementRef, Input, NgZone, OnChanges, OnDestroy, inject } from '@angular/core';
import { Subscription } from 'rxjs';
import { MyTasksService } from '../services/my-tasks.service';
import { WelcomeService } from '../services/welcome.service';

/** Écart entre deux lettres ; réduit pour un texte long : la dernière lettre part au plus tard à 2,5 s. */
const STEP_MS = 50;
const MAX_LAST_DELAY_MS = 2500;
/** Filet de sécurité : sans décision des fenêtres d'ouverture au bout de ce délai (lecture sans réponse), la vague part. */
const DECISION_TIMEOUT_MS = 4000;
/** Au-delà de cette longueur, un mot peut être coupé s'il est plus large que la ligne (pas de débordement). */
const LONG_WORD = 16;

interface Letter {
  key: string;
  /** Rang de la lettre dans la phrase (espaces entre les mots non comptées) : son tour dans la vague */
  i: number;
  g: string;
}
interface Word {
  key: string;
  letters: Letter[];
  long: boolean;
  /** Espace qui suit le mot (vide après le dernier) */
  gap: string;
}

/** Découpe en caractères tels qu'ils sont lus (une lettre accentuée ou un émoji composé ne sont jamais coupés). */
function graphemes(text: string): string[] {
  const Segmenter = (Intl as Partial<typeof Intl>).Segmenter;
  return Segmenter ? Array.from(new Segmenter('fr', { granularity: 'grapheme' }).segment(text), (s) => s.segment) : Array.from(text);
}

/**
 * Titre de l'Accueil : message d'accueil dont les lettres arrivent l'une après l'autre en montant, avec un fondu
 * bleuté — une vague qui parcourt la phrase, suivie d'une traîne bleue — à l'ouverture de l'application. Posé sur
 * `<h2 class="page-title home-greeting" app-home-welcome [text]="…" [account]="…">`.
 *  - Le texte est découpé en mots (jamais coupés en fin de ligne, séparés par de vraies espaces : les retours à la
 *    ligne sont ceux du texte entier) et chaque mot en lettres. Tout le texte est dans le titre dès le départ : sa
 *    place est réservée, rien ne bouge dessous. Le découpage reste le même une fois l'animation finie.
 *  - L'animation est en CSS (bloc « Accueil : message d'accueil » de redesign.css) : chaque lettre porte son rang
 *    (`--i`) et part `--pas` après la précédente : aucun minuteur lettre par lettre. Chaque lettre joue deux
 *    animations de même durée : la montée avec son fondu (`home-wave`) et la teinte (`home-wave-tint` : couleur
 *    d'accent `--primary` et léger halo, qui s'effacent vers la couleur du titre). Animations réduites (réglage
 *    « Animations » de Paramètres › Apparence, ou réglage du système en « Automatique » : `utils/motion.ts`) : les
 *    lettres apparaissent à leur tour par un simple fondu, bleuté lui aussi, sans déplacement ni halo. Le composant
 *    n'a rien à savoir de ce réglage : tout est dans la feuille de style.
 *  - Classes posées sur le titre : `wave-on` (animation à jouer ou en cours) et `wave-wait` (en attente : lettres
 *    invisibles, ou animation suspendue). La vague part quand l'Accueil est réellement sous les yeux : fenêtres
 *    d'ouverture décidées (`myTasks.startupDecided`), aucune fenêtre ouverte par-dessus, onglet visible. Une fenêtre
 *    ouverte ou l'onglet caché en cours de route la suspendent. Le texte ne reste jamais invisible : si la décision
 *    n'arrive pas (lecture restée sans réponse), la vague part au bout de 4 s — seul minuteur, annulé dès le départ.
 *  - Fin (premier `animationend` de la dernière lettre : ses deux animations finissent ensemble) : `welcome.finish()`,
 *    classes retirées — le titre retrouve exactement son état ordinaire, sans couleur ni ombre —, plus aucun écouteur
 *    ni minuteur.
 *    `WelcomeService` retient que la vague a été jouée : au retour sur l'Accueil, le texte est affiché entier.
 *  - Lecteurs d'écran : le titre contient le texte complet, lu une seule fois (`visually-hidden` : du vrai texte, car
 *    certains lecteurs d'écran ignorent `aria-label` sur un titre) ; les lettres animées leur sont masquées.
 */
@Component({
  selector: 'h2[app-home-welcome]',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: {
    '[attr.aria-hidden]': "text ? null : 'true'"
  },
  template: `<span class="visually-hidden">{{ text }}</span><span class="wave" aria-hidden="true" [style.--pas]="step">@for (w of words; track w.key) {<span class="wave-word" [class.wave-long]="w.long">@for (l of w.letters; track l.key) {<span class="wave-letter" [style.--i]="l.i">{{ l.g }}</span>}</span>{{ w.gap }}} @empty {&nbsp;}</span>`
})
export class HomeWelcomeComponent implements OnChanges, OnDestroy {
  /** Texte à afficher ; vide tant qu'il n'est pas connu (le titre garde alors la hauteur d'une ligne) */
  @Input() text = '';
  /** Compte affiché : la vague est rejouée quand on passe à un autre compte */
  @Input() account?: string;

  protected words: Word[] = [];
  /** Écart entre deux lettres (variable CSS `--pas`) */
  protected step = `${STEP_MS}ms`;

  private readonly welcome = inject(WelcomeService);
  private readonly myTasks = inject(MyTasksService);
  private readonly zone = inject(NgZone);
  private readonly host: HTMLElement = inject(ElementRef).nativeElement;
  /** Numéro du découpage : un texte changé recrée ses lettres, donc relance leur animation */
  private generation = 0;
  /** Vague à jouer ou en cours (classe `wave-on` posée, écouteurs en place) */
  private pending = false;
  /** La vague est partie : si l'on quitte l'Accueil avant la fin, elle est tenue pour jouée */
  private started = false;
  /** Délai d'attente de la décision écoulé : la vague n'attend plus qu'elle */
  private overdue = false;
  private timer?: ReturnType<typeof setTimeout>;
  private frame?: number;
  private observer?: MutationObserver;
  private decided?: Subscription;

  ngOnChanges(): void {
    this.stop();
    this.split();
    if (this.words.length === 0) {
      return;
    }
    this.welcome.begin(this.text, this.account);
    if (this.welcome.finished) {
      return;
    }
    this.pending = true;
    this.started = false;
    this.overdue = false;
    this.host.classList.add('wave-on', 'wave-wait');
    this.watch();
  }

  ngOnDestroy(): void {
    if (this.pending && this.started) {
      this.welcome.finish();
    }
    this.stop();
  }

  /** Mots, lettres et rang de chaque lettre. */
  private split(): void {
    const generation = ++this.generation;
    let count = 0;
    const parts = this.text.split(/([ \t\r\n]+)/);
    this.words = [];
    for (let p = 0; p < parts.length; p += 2) {
      const letters = graphemes(parts[p]).map((g) => ({ key: `${generation}:${count}`, i: count++, g }));
      if (letters.length > 0) {
        this.words.push({ key: `${generation}:m${p}`, letters, long: letters.length > LONG_WORD, gap: parts[p + 1] ? ' ' : '' });
      }
    }
    this.step = `${Math.min(STEP_MS, count > 1 ? MAX_LAST_DELAY_MS / (count - 1) : STEP_MS).toFixed(2)}ms`;
  }

  /** L'Accueil n'est pas (encore) sous les yeux : fenêtres d'ouverture pas décidées, fenêtre ouverte, onglet caché. */
  private hiddenFromView(): boolean {
    return (!this.myTasks.startupDecided && !this.overdue) || document.hidden || !!document.querySelector('.modal-backdrop');
  }

  /** Fait partir, suspend ou reprend la vague selon que l'Accueil est sous les yeux ou non. */
  private readonly check = (): void => {
    if (!this.pending) {
      return;
    }
    const wait = this.hiddenFromView();
    this.host.classList.toggle('wave-wait', wait);
    if (!wait) {
      this.started = true;
      this.clearTimer();
    }
  };

  /** Vérification à la prochaine image : les fenêtres que l'application vient de décider d'ouvrir sont alors affichées. */
  private readonly checkSoon = (): void => {
    if (this.frame === undefined) {
      this.frame = requestAnimationFrame(() => {
        this.frame = undefined;
        this.check();
      });
    }
  };

  /** Dernière lettre arrivée : la vague est jouée. */
  private readonly onAnimationEnd = (event: AnimationEvent): void => {
    const letters = this.host.querySelectorAll('.wave-letter');
    if (event.target === letters[letters.length - 1]) {
      this.welcome.finish();
      this.stop();
    }
  };

  /** Tant que la vague n'est pas finie : suit l'onglet (caché ou non), les fenêtres de l'application et leur décision. */
  private watch(): void {
    this.zone.runOutsideAngular(() => {
      this.host.addEventListener('animationend', this.onAnimationEnd);
      document.addEventListener('visibilitychange', this.check);
      this.observer = new MutationObserver(this.check);
      this.observer.observe(document.body, { childList: true, subtree: true });
      this.decided = this.myTasks.startupDecidedChange.subscribe(this.checkSoon);
      this.timer = setTimeout(() => {
        this.timer = undefined;
        this.overdue = true;
        this.check();
      }, DECISION_TIMEOUT_MS);
      this.checkSoon();
    });
  }

  private clearTimer(): void {
    if (this.timer !== undefined) {
      clearTimeout(this.timer);
      this.timer = undefined;
    }
  }

  private stop(): void {
    this.pending = false;
    this.host.classList.remove('wave-on', 'wave-wait');
    this.clearTimer();
    if (this.frame !== undefined) {
      cancelAnimationFrame(this.frame);
      this.frame = undefined;
    }
    this.host.removeEventListener('animationend', this.onAnimationEnd);
    document.removeEventListener('visibilitychange', this.check);
    this.observer?.disconnect();
    this.observer = undefined;
    this.decided?.unsubscribe();
    this.decided = undefined;
  }
}
