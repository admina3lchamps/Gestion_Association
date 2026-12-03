import {
  AfterViewChecked, ChangeDetectionStrategy, ChangeDetectorRef, Component, ElementRef, EventEmitter, HostListener, Input, NgZone, OnChanges, OnDestroy,
  Output, SimpleChanges, ViewChild, inject
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { IconComponent } from './icon.component';
import { placeBeside } from '../utils/popover-side';
import { scrollBehavior } from '../utils/motion';

/** Hauteur que la page garde tant qu'une liste est dépliée : variable posée sur la racine du document, lue par redesign.css */
const PAGE_KEEP = '--multi-choice-keep';

/** Choix proposé par une liste à choix multiples ; `group` : intitulé écrit avant le premier choix de chaque groupe. */
export interface MultiChoiceOption {
  value: string | number;
  label: string;
  group?: string;
}

/** Ligne de la liste : un choix, précédé de l'intitulé de son groupe s'il en est le premier. */
interface Row {
  option: MultiChoiceOption;
  /** Intitulé à écrire avant ce choix ; vide : aucun */
  heading: string;
  /** Identifiant de l'intitulé du groupe de ce choix (sa case le donne pour description) ; null : hors de tout groupe */
  headingId: string | null;
}

/**
 * Liste à choix multiples de la comptabilité (filtres du Journal) : un bouton qui dit ce qui est choisi — rien :
 * « Tous les comptes » ; un choix : son nom ; plusieurs : « 2 comptes », nommés dans son `title` — et, dessous, une
 * liste de cases à cocher. Dès qu'un choix est fait, le bouton porte la marque d'un filtre choisi (classe `filter-on` :
 * couleurs seules, sa boîte ne change pas). Chaque case cochée ou décochée est aussitôt émise (`changed` : nouveau tableau, dans l'ordre
 * des choix) ; la liste reste dépliée. Rien de coché : tout.
 *
 * Ce qui le distingue d'`app-multi-select` (multi-select.component.ts : filtres du Planning et de l'Historique, que la
 * coquille connaît) : choix groupés sous un intitulé, résumé au pluriel de ce qui est filtré (« 2 comptes »), retour du
 * téléphone, liste jamais hors de l'écran, et tout cocher n'y revient pas à ne pas filtrer (un mouvement n'a ni nature
 * ni rattachement : il ne passe aucun de ces filtres).
 *
 * La liste est propre à un écran chargé à la demande, que la coquille ne connaît pas (modèle : « Réglages » de la
 * comptabilité). Une seule est dépliée à la fois ; elle se replie par son bouton, par Échap (le foyer revient au
 * bouton), par un appui ailleurs, quand le foyer la quitte (Tab) et par le retour du téléphone : tant qu'elle est
 * dépliée, l'élément porte `data-back-depth` et contient un bouton caché `.sp-back-hook`, que la coquille actionne.
 * Sa place (`placeBeside`) est mesurée à chaque passe tant qu'elle est dépliée. Dépliée, elle est amenée à l'écran,
 * et la page ne devient pas plus courte sous elle (`keepPage`). Styles : bloc « Liste à choix multiples de la
 * comptabilité » de redesign.css.
 */
@Component({
  selector: 'app-multi-choice',
  standalone: true,
  imports: [CommonModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div #holder class="multi-choice" [class.open]="open" [attr.data-back-depth]="open ? 1 : null">
      <button #button type="button" class="gym-filter multi-choice-toggle" [class.filter-on]="values.length > 0" [attr.aria-expanded]="open"
              [attr.aria-controls]="open ? id : null" [attr.aria-label]="label + ' : ' + summary" [attr.title]="detail || null"
              (click)="flip()">
        <span class="multi-choice-sizer" aria-hidden="true" *ngFor="let text of sizers; trackBy: trackSizer">{{ text }}</span>
        <span class="multi-choice-text">{{ summary }}</span><app-icon class="sm" name="chev-down"></app-icon>
      </button>
      <div #list class="popover multi-choice-list" [id]="id" role="group" [attr.aria-label]="label" *ngIf="open">
        <button type="button" class="sp-back-hook" hidden aria-hidden="true" tabindex="-1" (click)="close()"></button>
        <button type="button" class="menu-item multi-choice-all" [attr.aria-pressed]="values.length === 0" [attr.data-label]="all"
                (click)="clear()"><span>{{ all }}</span></button>
        <ng-container *ngFor="let r of rows; trackBy: trackRow">
          <div class="multi-choice-group" *ngIf="r.heading" [attr.id]="r.headingId">{{ r.heading }}</div>
          <label class="multi-choice-option">
            <input type="checkbox" [checked]="chosen.has(r.option.value)" [attr.aria-describedby]="r.headingId"
                   (change)="toggle(r.option.value)" />
            <span>{{ r.option.label }}</span>
          </label>
        </ng-container>
      </div>
    </div>
  `
})
export class MultiChoiceComponent implements OnChanges, AfterViewChecked, OnDestroy {
  private static count = 0;
  /** Liste dépliée qui fait garder sa hauteur à la page (voir `keepPage`) */
  private static keeper: MultiChoiceComponent | null = null;
  /**
   * Bas de l'écran, dans la page, au moment du dernier choix fait dans une liste dépliée, ou du passage d'une liste à
   * la suivante (`flip`) ; 0 : aucun. Commun aux listes : celle que l'on déplie pendant qu'une autre tient la page garde
   * cette hauteur — on passe d'un filtre au suivant sans que la page bouge.
   */
  private static floor = 0;
  /** La hauteur gardée va être rendue à la page (voir `releasePage`) */
  private static release: ReturnType<typeof setTimeout> | null = null;

  /** Cette liste tient désormais la hauteur de la page : elle ne sera pas rendue tant qu'elle reste dépliée. */
  private static hold(list: MultiChoiceComponent): void {
    if (MultiChoiceComponent.release !== null) {
      clearTimeout(MultiChoiceComponent.release);
      MultiChoiceComponent.release = null;
    }
    MultiChoiceComponent.keeper = list;
  }

  /** Nom lu : « Filtrer par compte » */
  @Input() label = '';
  /** Texte du bouton quand rien n'est choisi : « Tous les comptes » — aussi la ligne qui retire les choix */
  @Input() all = '';
  /** Pluriel du résumé : « comptes » → « 2 comptes » */
  @Input() many = '';
  /** Choix proposés, dans l'ordre (même tableau tant qu'ils ne changent pas) */
  @Input() options: MultiChoiceOption[] = [];
  /** Valeurs choisies ; vide : tout */
  @Input() values: (string | number)[] = [];
  /** Nouveau choix, à chaque case cochée ou décochée : un nouveau tableau, dans l'ordre des choix proposés */
  @Output() changed = new EventEmitter<(string | number)[]>();

  /** Identifiant de la liste, que son bouton désigne (`aria-controls`) */
  readonly id = `multi-choice-${++MultiChoiceComponent.count}`;
  open = false;
  /** Lignes gardées : les mêmes tant que les choix proposés ne changent pas (cases non recréées) */
  rows: Row[] = [];
  chosen = new Set<string | number>();
  /** Ce que dit le bouton : « Tous les comptes », « Caisse », « 2 comptes » */
  summary = '';
  /** Noms de tout ce qui est choisi (`title` du bouton) ; vide si rien ne l'est */
  detail = '';
  /**
   * Tous les textes que le bouton peut porter : chacun y est écrit sans s'afficher, à la place même du résumé. Le
   * bouton a ainsi la largeur du plus long et, quand la place manque et qu'ils passent à la ligne (smartphone, texte
   * agrandi), la hauteur du plus haut (deux lignes au plus : redesign.css) — ni l'une ni l'autre ne change avec le
   * résumé, et la liste dépliée ne bouge pas sous le pointeur ou le doigt.
   */
  sizers: string[] = [];

  @ViewChild('holder', { static: true }) private holder!: ElementRef<HTMLElement>;
  @ViewChild('button', { static: true }) private button!: ElementRef<HTMLButtonElement>;
  @ViewChild('list') private list?: ElementRef<HTMLElement>;
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly changes = inject(ChangeDetectorRef);
  private readonly zone = inject(NgZone);
  /** La liste, dépliée, n'est plus affichée : son repli est demandé (voir `ngAfterViewChecked`) */
  private folding = false;
  /** Le dernier geste est une touche du clavier, pas un appui du pointeur (voir `onFocusOut`) */
  private byKey = false;
  private readonly keyed = (): void => {
    this.byKey = true;
  };
  private readonly pressed = (): void => {
    this.byKey = false;
  };
  /**
   * Un appui ailleurs replie la liste — sur le bouton d'une autre aussi : une seule est dépliée à la fois. Écouté en
   * phase de capture : un clic que sa cible ne laisse pas remonter (case « Pointé » ou case de sélection d'une
   * écriture) la replie comme les autres. Aucune passe de détection pendant le clic : la liste est seulement notée
   * repliée, et l'écran refait une fois que la cible a traité le clic — en une passe, la liste repliée et ce que le
   * clic demandait. Sinon la coquille verrait un niveau de « retour » de moins AVANT un changement d'écran (elle
   * ferait reculer l'historique derrière lui : on reviendrait ici), et la liste voisine, dépliée par ce même clic,
   * ne pourrait pas reprendre la hauteur gardée avant qu'elle ne soit rendue.
   */
  private readonly clicked = (event: Event): void => {
    if (this.open && !event.composedPath().includes(this.host.nativeElement)) {
      this.open = false;
      // (posé hors de la zone d'Angular, comme cette écoute : la passe est demandée après le clic)
      setTimeout(() => this.zone.run(() => this.changes.markForCheck()));
    }
  };

  constructor() {
    // Hors de la zone d'Angular : une touche ou un appui ne demande aucune passe de détection ; seul le clic qui
    // replie la liste y revient
    this.zone.runOutsideAngular(() => {
      document.addEventListener('keydown', this.keyed, true);
      document.addEventListener('pointerdown', this.pressed, true);
      document.addEventListener('click', this.clicked, true);
    });
  }
  /** Une case vient d'être actionnée : les cases sont remises d'accord avec les valeurs reçues */
  private recheck = false;
  /** La liste vient d'être dépliée : elle est à amener à l'écran */
  private reveal = false;

  ngOnChanges(changes: SimpleChanges): void {
    this.chosen = new Set(this.values);
    const picked = this.options.filter((o) => this.chosen.has(o.value));
    this.summary = this.values.length === 0 ? this.all
      : this.values.length === 1 ? picked[0]?.label ?? '1 choix' : `${this.values.length} ${this.many}`;
    this.detail = picked.map((o) => o.label).join(', ');
    if (changes['options'] || changes['all'] || changes['many']) {
      this.sizers = [...new Set([this.all, ...this.options.map((o) => o.label), `${'0'.repeat(String(this.options.length).length)} ${this.many}`])];
    }
    if (!changes['options']) {
      return;
    }
    let group = '';
    let headingId: string | null = null;
    let groups = 0;
    this.rows = this.options.map((option) => {
      const named = option.group ?? '';
      const first = named !== group;
      if (first) {
        group = named;
        headingId = named ? `${this.id}-g${++groups}` : null;
      }
      return { option, heading: first ? named : '', headingId };
    });
  }

  /**
   * Liste dépliée : sa place est mesurée à chaque passe (le bouton a pu changer de place : écran tourné, fenêtre
   * redimensionnée), et la page reste assez haute pour elle. Elle vient d'être dépliée : la page défile juste assez
   * pour la montrer en entier (marges : redesign.css). Une case sans modèle ne revient pas d'elle-même à sa place
   * quand le choix n'a pas été retenu : après chaque geste, les cases sont comparées aux valeurs reçues.
   */
  ngAfterViewChecked(): void {
    if (!this.open) {
      this.releasePage();
      return;
    }
    if (this.button.nativeElement.getClientRects().length === 0) {
      // Le bouton n'est plus affiché, liste dépliée (barre des filtres repliée, fenêtre passée sous la largeur d'un
      // smartphone) : rien de « déplié » ne reste caché — ni hauteur gardée par la page, ni niveau de « retour ».
      // Le repli se fait après cette passe : on ne change pas ce qu'elle vient de vérifier.
      this.releasePage();
      if (!this.folding) {
        this.folding = true;
        Promise.resolve().then(() => {
          this.folding = false;
          this.open = false;
          this.changes.markForCheck();
        });
      }
      return;
    }
    placeBeside(this.holder.nativeElement, this.button.nativeElement);
    this.keepPage();
    if (this.reveal) {
      this.reveal = false;
      this.list?.nativeElement.scrollIntoView({ block: 'nearest', inline: 'nearest', behavior: scrollBehavior() });
    }
    if (this.recheck) {
      this.recheck = false;
      this.holder.nativeElement.querySelectorAll<HTMLInputElement>('.multi-choice-option input').forEach((box, i) => {
        const row = this.rows[i];
        const wanted = !!row && this.chosen.has(row.option.value);
        if (box.checked !== wanted) {
          box.checked = wanted;
        }
      });
    }
  }

  /**
   * Le bouton déplie la liste, ou la replie. Dépliée par le clic même qui vient de replier une autre liste : elle reprend
   * aussitôt la hauteur que la page gardait pour celle-ci (`hold`), avant qu'elle ne soit rendue — et, choix fait ou
   * non dans la première, ce qui est affiché à cet instant le reste : la page ne bouge pas d'un filtre au suivant.
   */
  flip(): void {
    this.open = !this.open;
    this.reveal = this.open;
    if (this.open) {
      if (MultiChoiceComponent.keeper !== null || MultiChoiceComponent.release !== null) {
        MultiChoiceComponent.floor = Math.max(MultiChoiceComponent.floor, Math.ceil(window.scrollY + window.innerHeight));
      }
      MultiChoiceComponent.hold(this);
    }
  }

  toggle(value: string | number): void {
    const next = new Set(this.chosen);
    if (!next.delete(value)) {
      next.add(value);
    }
    this.recheck = true;
    // Avant que l'écran change : la page garde, sous la liste dépliée, la hauteur affichée à cet instant
    MultiChoiceComponent.floor = Math.ceil(window.scrollY + window.innerHeight);
    this.keepPage();
    this.changed.emit(this.options.filter((o) => next.has(o.value)).map((o) => o.value));
  }

  /** « Tous… » : retire les choix (rien à retirer : rien n'est émis) ; la liste reste dépliée. */
  clear(): void {
    if (this.values.length > 0) {
      this.changed.emit([]);
    }
  }

  /**
   * Tant que la liste est dépliée, la page reste assez haute pour la montrer en entier — elle est souvent plus longue
   * que ce qui reste d'écritures sous elle — et, après un choix, au moins aussi haute que ce qui était affiché à cet
   * instant : un choix peut raccourcir la page (moins d'écritures), et défilée, elle remonterait alors sous le
   * pointeur, la liste avec elle. Cette hauteur est posée sur la racine du document (`--multi-choice-keep`) : c'est la
   * coquille qui la garde (redesign.css), pas une boîte qui en dépasserait — le menu latéral, figé sur la hauteur de
   * l'écran, reste entier — et elle la prend sans transition : une image de retard (animations réduites : tout
   * changement y est une transition de 0,01 ms) suffirait à faire remonter la page. Sous la liste, la page garde
   * l'espace que la feuille de style demande entre elle et le bas de l'écran (`scroll-margin-bottom` : la barre du
   * bas, sur smartphone). Le bas de la liste est celui qu'elle aura une fois apparue : elle arrive par un fondu qui la
   * monte de 6 px (`.popover`), et son cadre à l'écran, à l'instant où elle se déplie, est encore 6 px trop bas — la
   * page en garderait 6 px de trop, rendus à la passe suivante : défilée tout en bas pour montrer la liste, elle
   * remonterait d'autant au geste suivant. Rien n'est écrit si rien n'a changé ; la liste repliée, la page reprend sa
   * hauteur.
   */
  private keepPage(): void {
    const list = this.list?.nativeElement;
    let shown = 0;
    if (list) {
      const style = getComputedStyle(list);
      const rise = new DOMMatrixReadOnly(style.transform).m42;
      shown = Math.ceil(list.getBoundingClientRect().bottom - rise + window.scrollY + (parseFloat(style.scrollMarginBottom) || 0));
    }
    const height = `${Math.max(MultiChoiceComponent.floor, shown)}px`;
    const root = document.documentElement.style;
    MultiChoiceComponent.hold(this);
    if (root.getPropertyValue(PAGE_KEEP) !== height) {
      root.setProperty(PAGE_KEEP, height);
    }
  }

  /**
   * Liste repliée : la page reprend sa hauteur — une fois le geste en cours terminé, et seulement si aucune autre liste
   * n'a été dépliée entre-temps. Le clic qui replie celle-ci déplie peut-être sa voisine : la hauteur gardée lui passe
   * (`hold`), et la page ne saute pas d'un filtre au suivant.
   *
   * @param now sans attendre (composant détruit)
   */
  private releasePage(now = false): void {
    if (MultiChoiceComponent.keeper !== this) {
      return;
    }
    MultiChoiceComponent.keeper = null;
    const give = (): void => {
      MultiChoiceComponent.release = null;
      if (MultiChoiceComponent.keeper === null) {
        MultiChoiceComponent.floor = 0;
        document.documentElement.style.removeProperty(PAGE_KEEP);
      }
    };
    if (now) {
      give();
    } else if (MultiChoiceComponent.release === null) {
      // Hors de la zone d'Angular : rendre sa hauteur à la page ne demande aucune passe de détection
      this.zone.runOutsideAngular(() => {
        MultiChoiceComponent.release = setTimeout(give);
      });
    }
  }

  /** Écran quitté liste dépliée : la page ne garde rien de cette hauteur. */
  ngOnDestroy(): void {
    document.removeEventListener('keydown', this.keyed, true);
    document.removeEventListener('pointerdown', this.pressed, true);
    document.removeEventListener('click', this.clicked, true);
    this.releasePage(true);
  }

  /** Retour du téléphone (bouton caché actionné par la coquille) : la liste se replie, le foyer revient au bouton. */
  close(): void {
    this.open = false;
    this.button.nativeElement.focus();
  }

  /**
   * Échap replie la liste et rend le foyer au bouton. La touche est consommée : sinon, sur un écran étroit, le
   * navigateur la transmettrait aussi au niveau de « retour » suivant (sélection d'écritures en cours : elle se
   * terminerait du même geste).
   */
  @HostListener('document:keydown.escape', ['$event'])
  onEscape(event: Event): void {
    if (this.open) {
      event.preventDefault();
      this.close();
    }
  }

  /**
   * Le foyer quitte le bouton et sa liste pour un autre élément, au clavier (Tab) : la liste se replie. Pas quand il
   * part parce qu'un bouton vient d'être pressé ailleurs à la souris ou au doigt : c'est le clic qui la repliera
   * (`clicked`). Repliée dès l'appui, elle rendrait à la page sa hauteur (`keepPage`) entre l'appui et le relâchement —
   * tout remonterait sous le pointeur resté immobile, et le clic n'arriverait pas au bouton visé.
   */
  @HostListener('focusout', ['$event'])
  onFocusOut(event: FocusEvent): void {
    const next = event.relatedTarget;
    if (this.open && this.byKey && next instanceof Node && !this.host.nativeElement.contains(next)) {
      this.open = false;
    }
  }

  trackRow(_: number, row: Row): string | number {
    return row.option.value;
  }

  trackSizer(_: number, text: string): string {
    return text;
  }
}
