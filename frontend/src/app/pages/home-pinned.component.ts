import { ChangeDetectionStrategy, ChangeDetectorRef, Component, ElementRef, EventEmitter, Injector, Input, NgZone, OnChanges, OnDestroy,
  Output, SimpleChanges, ViewChild, afterNextRender, inject } from '@angular/core';
import { ActiveMessage } from '../models/planning.models';
import { IconComponent } from '../components/icon.component';
import { scrollBehavior } from '../utils/motion';

/** Lignes du texte montrées tant que le message est replié */
const FOLDED_LINES = 6;

let nextId = 0;

/**
 * Message épinglé par le bureau, en haut de l'Accueil : bandeau bleu (fond `--primary-soft`, liseré `--primary` à
 * gauche), libellé « Message du bureau », titre, texte, et bouton × qui le masque pour soi (`dismiss`, que l'Accueil
 * relie à `MessagesService.closePinned`). Posé sur `<section app-home-pinned [message]="…" (dismiss)="…">`.
 *  - Lecteurs d'écran : une région nommée « Message du bureau » suivie du titre (`aria-labelledby`), atteignable par
 *    les raccourcis des régions et des titres. Pas de zone `role="status"` : elle pourrait relire tout le message
 *    (jusqu'à 4 000 caractères) à son apparition ou à une relecture des messages.
 *  - Un long texte ne repousse pas tout l'Accueil : replié sur `FOLDED_LINES` lignes (`-webkit-line-clamp`, bloc
 *    « Accueil : message épinglé » de redesign.css), avec un bouton « Lire la suite » / « Réduire »
 *    (`aria-expanded`, `aria-controls`). Le bouton n'apparaît que si le texte dépasse d'au moins deux lignes (en
 *    replier une seule ne ferait rien gagner : le bouton prend lui-même une ligne). Le nombre de lignes se MESURE
 *    (hauteur entière du texte, `scrollHeight`, rapportée à sa hauteur de ligne) : à chaque changement de taille du
 *    paragraphe (`ResizeObserver` : largeur de l'écran, taille du texte, zoom de texte du téléphone, police chargée)
 *    et après chaque changement de message. Le texte replié reste entier pour les lecteurs d'écran.
 *  - Un autre message replie le texte.
 */
@Component({
  selector: 'section[app-home-pinned]',
  standalone: true,
  imports: [IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: {
    class: 'card pinned',
    '[attr.aria-labelledby]': 'kickerId + " " + titleId'
  },
  template: `<span class="pin-ico" aria-hidden="true"><app-icon name="pin"></app-icon></span>
<div class="pin-text">
  <p class="pin-kicker" [id]="kickerId">Message du bureau</p>
  <h3 class="pin-title" [id]="titleId">{{ message.title }}</h3>
  @if (message.body) {
    <p #body class="pin-body" [id]="bodyId" [class.pin-folded]="foldable && !expanded">{{ message.body }}</p>
    @if (foldable) {
      <button type="button" class="pin-more" [attr.aria-expanded]="expanded" [attr.aria-controls]="bodyId" (click)="toggle($event)">
        {{ expanded ? 'Réduire' : 'Lire la suite' }}<app-icon class="sm" name="chev-down"></app-icon></button>
    }
  }
</div>
<button type="button" class="icon-btn pin-close" (click)="dismiss.emit()" title="Masquer ce message" aria-label="Masquer ce message"><app-icon class="sm" name="x"></app-icon></button>`
})
export class HomePinnedComponent implements OnChanges, OnDestroy {
  @Input({ required: true }) message!: ActiveMessage;
  /** × : masquer le message pour soi */
  @Output() readonly dismiss = new EventEmitter<void>();

  protected readonly kickerId = `pin-kicker-${++nextId}`;
  protected readonly titleId = `pin-title-${nextId}`;
  protected readonly bodyId = `pin-body-${nextId}`;
  protected expanded = false;
  /** Le texte dépasse assez pour être replié : bouton « Lire la suite » affiché */
  protected foldable = false;

  private readonly zone = inject(NgZone);
  private readonly cdr = inject(ChangeDetectorRef);
  private readonly injector = inject(Injector);
  private observer?: ResizeObserver;
  private bodyEl?: HTMLElement;

  @ViewChild('body') set body(ref: ElementRef<HTMLElement> | undefined) {
    const el = ref?.nativeElement;
    if (el === this.bodyEl) {
      return;
    }
    this.observer?.disconnect();
    this.bodyEl = el;
    if (el && typeof ResizeObserver !== 'undefined') {
      this.zone.runOutsideAngular(() => {
        this.observer ??= new ResizeObserver(() => this.measure());
        this.observer.observe(el);
      });
    }
  }

  ngOnChanges(changes: SimpleChanges): void {
    const previous = changes['message']?.previousValue as ActiveMessage | undefined;
    if (previous && previous.id !== this.message.id) {
      this.expanded = false;
    }
    afterNextRender(() => this.measure(), { injector: this.injector });
  }

  ngOnDestroy(): void {
    this.observer?.disconnect();
  }

  protected toggle(event: MouseEvent): void {
    this.expanded = !this.expanded;
    if (!this.expanded) {
      const button = event.currentTarget as HTMLElement;
      afterNextRender(() => button.scrollIntoView({ block: 'nearest', behavior: scrollBehavior() }), { injector: this.injector });
    }
  }

  /** Nombre de lignes du texte entier (replié ou non : `scrollHeight` compte aussi la partie cachée) */
  private measure(): void {
    const el = this.bodyEl;
    let foldable = false;
    if (el && el.isConnected) {
      const lineHeight = parseFloat(getComputedStyle(el).lineHeight);
      foldable = lineHeight > 0 && Math.round(el.scrollHeight / lineHeight) > FOLDED_LINES + 1;
    }
    if (foldable !== this.foldable) {
      this.zone.run(() => {
        this.foldable = foldable;
        this.cdr.markForCheck();
      });
    }
  }
}
