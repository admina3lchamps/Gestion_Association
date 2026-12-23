import { IconComponent } from './icon.component';
import {
  AfterViewInit, ChangeDetectionStrategy, ChangeDetectorRef, Component, ElementRef, EventEmitter, HostListener, Input,
  NgZone, OnDestroy, OnInit, Output, ViewChild
} from '@angular/core';
import { todayIso } from '../utils/dates';
import {
  WEEK_DAYS, addDaysIso, addMonthsIso, clampIso, dayLabel, isoOf, monthLabel, monthWeeks, parseIso,
  weekEndIso, weekStartIso
} from '../utils/calendar';

/**
 * Calendrier de l'application, ouvert sous le bouton 📅 d'un champ de date, avec « Aujourd'hui » en bas — ce que le
 * calendrier du navigateur ne permet pas. Remplace celui-ci là où le champ propose la date du jour (tâches, champs
 * `app-date-input`).
 *
 * Le parent l'affiche tant qu'il est ouvert (`@if`) et le referme sur `closed`. Un jour choisi (clic, Entrée) émet
 * `picked` puis `closed` ; « Aujourd'hui » émet `today` et le calendrier RESTE ouvert, sur le jour posé par le parent
 * (entrée `value`). Échap, un clic en dehors ou le retour du téléphone le referment sans rien changer — jamais la
 * fenêtre qui le contient : la classe `ms-panel` (liste ouverte de l'application) fait que la coquille et
 * l'application Android lui envoient Échap au lieu de fermer la fenêtre, et le clic en dehors est retenu.
 *
 * Clavier (motif « date picker dialog » de l'ARIA APG) : flèches (jour, semaine), Origine / Fin (lundi, dimanche),
 * Page préc. / suiv. (mois ; avec Maj : année), Entrée ou Espace pour choisir, Tab reste dans le calendrier. Le focus
 * y entre à l'ouverture et revient au 📅 à la fermeture par Échap ou par un choix.
 */
@Component({
  selector: 'app-calendar-popup',
  standalone: true,
  imports: [IconComponent],
  template: `
    <div #panel class="cal-panel ms-panel" role="dialog" aria-modal="true" [attr.aria-label]="label"
         (keydown)="onKeydown($event)">
      <div class="cal-head">
        <button type="button" class="cal-nav" (click)="shiftMonth(-1)" [disabled]="!canPrev"
                aria-label="Mois précédent" title="Mois précédent"><app-icon class="sm" name="chev-left"></app-icon></button>
        <span class="cal-title" [id]="titleId" aria-live="polite">{{ title }}</span>
        <button type="button" class="cal-nav" (click)="shiftMonth(1)" [disabled]="!canNext"
                aria-label="Mois suivant" title="Mois suivant"><app-icon class="sm" name="chev-right"></app-icon></button>
      </div>
      <table class="cal-grid" role="grid" [attr.aria-labelledby]="titleId">
        <thead>
          <tr>
            @for (d of weekDays; track $index) {
              <th scope="col" [attr.abbr]="d.name"><span aria-hidden="true">{{ d.short }}</span><span class="visually-hidden">{{ d.name }}</span></th>
            }
          </tr>
        </thead>
        <tbody>
          @for (week of weeks; track $index) {
            <tr>
              @for (day of week; track $index) {
                @if (day) {
                  <td class="cal-day" [attr.data-iso]="day" [attr.tabindex]="day === focusIso ? 0 : -1"
                      [class.selected]="day === selected" [class.today]="day === todayDate" [class.off]="isOut(day)"
                      [attr.aria-selected]="day === selected" [attr.aria-current]="day === todayDate ? 'date' : null"
                      [attr.aria-disabled]="isOut(day) ? 'true' : null"
                      (click)="choose(day)"><span aria-hidden="true">{{ numberOf(day) }}</span><span class="visually-hidden">{{ nameOf(day) }}</span></td>
                } @else {
                  <td class="cal-empty"></td>
                }
              }
            </tr>
          }
        </tbody>
      </table>
      <div class="cal-foot">
        <button type="button" class="cal-today" (click)="pickToday()" [disabled]="isOut(todayDate)"
                [title]="todayTitle">Aujourd'hui</button>
      </div>
    </div>
  `,
  changeDetection: ChangeDetectionStrategy.Eager
})
export class CalendarPopupComponent implements OnInit, AfterViewInit, OnDestroy {
  private static nextId = 0;

  /** Bouton 📅 qui a ouvert le calendrier : le calendrier se place dessous et lui rend le focus. */
  @Input({ required: true }) anchor!: HTMLElement;
  /** Nom du calendrier lu par les lecteurs d'écran (« Choisir la date : Date de la tâche »). */
  @Input() label = 'Choisir la date';
  /** Bornes facultatives (ISO) : les jours hors bornes ne se choisissent pas. */
  @Input() min?: string | null;
  @Input() max?: string | null;

  /** Date du champ (ISO) : jour choisi, et mois affiché à l'ouverture et après « Aujourd'hui ». */
  @Input()
  set value(iso: string | null | undefined) {
    this.selected = parseIso(iso) ? iso! : '';
    this.showDay(clampIso(this.selected || this.todayDate, this.min, this.max));
  }

  /** Jour choisi (clic, Entrée) : le calendrier se referme ensuite (`closed`). */
  @Output() picked = new EventEmitter<string>();
  /** « Aujourd'hui » : le parent pose la date du jour ; le calendrier reste ouvert. */
  @Output() today = new EventEmitter<string>();
  /** Le parent retire le calendrier. */
  @Output() closed = new EventEmitter<void>();

  @ViewChild('panel', { static: true }) private panel!: ElementRef<HTMLElement>;

  readonly weekDays = WEEK_DAYS;
  readonly titleId = `cal-title-${CalendarPopupComponent.nextId++}`;
  readonly todayDate = todayIso();
  selected = '';
  /** Jour qui porte le focus de la grille (un seul jour atteignable par Tab). */
  focusIso = this.todayDate;
  viewYear = 0;
  viewMonth = 0;
  /** Semaines du mois affiché : même tableau tant que le mois ne change pas (cases jamais recréées). */
  weeks: (string | null)[][] = [];

  private readonly onPointerDown = (e: PointerEvent) => this.onOutsidePointer(e);
  private readonly onViewport = () => this.position();

  constructor(private cdr: ChangeDetectorRef, private zone: NgZone) {}

  get title(): string {
    return monthLabel(this.viewYear, this.viewMonth);
  }

  get todayTitle(): string {
    const p = parseIso(this.todayDate)!;
    const pad = (n: number) => String(n).padStart(2, '0');
    return `Mettre la date d'aujourd'hui (${pad(p.day)}/${pad(p.month + 1)}/${p.year})`;
  }

  get canPrev(): boolean {
    return !this.min || isoOf(this.viewYear, this.viewMonth, 0) >= this.min;
  }

  get canNext(): boolean {
    return !this.max || isoOf(this.viewYear, this.viewMonth + 1, 1) <= this.max;
  }

  ngOnInit(): void {
    // Bornes reçues après la date, ou date absente : mois du jour retenu, ramené entre les bornes
    this.showDay(clampIso(this.selected || this.todayDate, this.min, this.max));
  }

  ngAfterViewInit(): void {
    this.position();
    this.focusDay();
    this.zone.runOutsideAngular(() => {
      window.addEventListener('scroll', this.onViewport, true);
      window.addEventListener('resize', this.onViewport);
      window.visualViewport?.addEventListener('resize', this.onViewport);
    });
    window.addEventListener('pointerdown', this.onPointerDown, true);
  }

  ngOnDestroy(): void {
    window.removeEventListener('scroll', this.onViewport, true);
    window.removeEventListener('resize', this.onViewport);
    window.visualViewport?.removeEventListener('resize', this.onViewport);
    window.removeEventListener('pointerdown', this.onPointerDown, true);
  }

  isOut(iso: string): boolean {
    return (!!this.min && iso < this.min) || (!!this.max && iso > this.max);
  }

  nameOf(iso: string): string {
    return dayLabel(iso);
  }

  numberOf(iso: string): number {
    return Number(iso.slice(8, 10));
  }

  choose(iso: string): void {
    if (this.isOut(iso)) {
      return;
    }
    this.picked.emit(iso);
    this.close(true);
  }

  pickToday(): void {
    if (this.isOut(this.todayDate)) {
      return;
    }
    this.showDay(this.todayDate);
    this.today.emit(this.todayDate);
  }

  shiftMonth(delta: number): void {
    this.showDay(clampIso(addMonthsIso(this.focusIso, delta), this.min, this.max));
  }

  onKeydown(e: KeyboardEvent): void {
    if (e.key === 'Escape') {
      e.preventDefault();
      e.stopPropagation();
      this.close(true);
      return;
    }
    if (e.key === 'Tab') {
      this.keepTabInside(e);
      return;
    }
    const onDay = (e.target as HTMLElement | null)?.classList.contains('cal-day');
    if (!onDay || e.altKey || e.ctrlKey || e.metaKey) {
      return;
    }
    let next: string | null = null;
    switch (e.key) {
      case 'ArrowLeft': next = addDaysIso(this.focusIso, -1); break;
      case 'ArrowRight': next = addDaysIso(this.focusIso, 1); break;
      case 'ArrowUp': next = addDaysIso(this.focusIso, -7); break;
      case 'ArrowDown': next = addDaysIso(this.focusIso, 7); break;
      case 'Home': next = weekStartIso(this.focusIso); break;
      case 'End': next = weekEndIso(this.focusIso); break;
      case 'PageUp': next = addMonthsIso(this.focusIso, e.shiftKey ? -12 : -1); break;
      case 'PageDown': next = addMonthsIso(this.focusIso, e.shiftKey ? 12 : 1); break;
      case 'Enter':
      case ' ':
        e.preventDefault();
        this.choose(this.focusIso);
        return;
      default:
        return;
    }
    e.preventDefault();
    this.showDay(clampIso(next, this.min, this.max));
    this.focusDay();
  }

  /** Échap envoyé au document (retour du téléphone : coquille ou application Android) : referme le calendrier seul. */
  @HostListener('document:keydown.escape')
  onDocumentEscape(): void {
    // Après les autres écouteurs : la coquille voit encore le calendrier (.ms-panel) et laisse la fenêtre ouverte
    setTimeout(() => this.close(true));
  }

  private close(restoreFocus: boolean): void {
    if (restoreFocus && this.anchor?.isConnected) {
      this.anchor.focus({ preventScroll: true });
    }
    this.closed.emit();
  }

  /** Clic en dehors : referme le calendrier sans rien changer ; le clic lui-même ne va pas plus loin (fenêtre gardée). */
  private onOutsidePointer(e: PointerEvent): void {
    const target = e.target as Node | null;
    if (!target || this.panel.nativeElement.contains(target) || this.anchor?.contains(target)) {
      return;
    }
    swallowNextClick();
    this.close(false);
  }

  /** Affiche le mois du jour et y pose le focus de la grille. */
  private showDay(iso: string): void {
    const p = parseIso(iso);
    if (!p) {
      return;
    }
    this.focusIso = iso;
    if (p.year !== this.viewYear || p.month !== this.viewMonth || this.weeks.length === 0) {
      this.viewYear = p.year;
      this.viewMonth = p.month;
      this.weeks = monthWeeks(p.year, p.month);
    }
  }

  private focusDay(): void {
    this.cdr.detectChanges();
    this.panel.nativeElement.querySelector<HTMLElement>(`td[data-iso="${this.focusIso}"]`)?.focus({ preventScroll: true });
  }

  private keepTabInside(e: KeyboardEvent): void {
    const items = Array.from(this.panel.nativeElement.querySelectorAll<HTMLElement>('button:not(:disabled), td[tabindex="0"]'));
    if (items.length === 0) {
      return;
    }
    const first = items[0];
    const last = items[items.length - 1];
    if (e.shiftKey && document.activeElement === first) {
      e.preventDefault();
      last.focus();
    } else if (!e.shiftKey && document.activeElement === last) {
      e.preventDefault();
      first.focus();
    }
  }

  /**
   * Sous le 📅 (au-dessus s'il n'y a pas la place), dans l'écran ; centré sur smartphone. Position fixe corrigée
   * d'après la place réelle : une fenêtre animée (transform) devient la référence d'un élément fixe.
   */
  private position(): void {
    const el = this.panel.nativeElement;
    const anchor = this.anchor?.getBoundingClientRect();
    if (!anchor) {
      return;
    }
    const vw = document.documentElement.clientWidth || window.innerWidth;
    const vh = window.visualViewport?.height ?? window.innerHeight;
    const w = el.offsetWidth;
    const h = el.offsetHeight;
    const margin = 8;
    const left = vw <= 768
      ? Math.max(margin, (vw - w) / 2)
      : Math.max(margin, Math.min(anchor.left, vw - w - margin));
    let top = anchor.bottom + 4;
    if (top + h > vh - margin) {
      top = anchor.top - h - 4 >= margin ? anchor.top - h - 4 : Math.max(margin, vh - h - margin);
    }
    el.style.left = `${left}px`;
    el.style.top = `${top}px`;
    const placed = el.getBoundingClientRect();
    el.style.left = `${left + (left - placed.left)}px`;
    el.style.top = `${top + (top - placed.top)}px`;
  }
}

/**
 * Retient le clic qui suit un appui en dehors du calendrier : comme le calendrier du navigateur, cet appui ne fait
 * que le refermer (le fond d'une fenêtre ne la ferme pas, un bouton n'agit pas). Oublié au geste suivant.
 */
function swallowNextClick(): void {
  const stop = (e: Event) => {
    e.stopPropagation();
    e.preventDefault();
    done();
  };
  let timer = 0;
  const done = () => {
    window.removeEventListener('click', stop, true);
    window.removeEventListener('pointerdown', done, true);
    clearTimeout(timer);
  };
  window.addEventListener('click', stop, true);
  timer = window.setTimeout(done, 1000);
  setTimeout(() => window.addEventListener('pointerdown', done, true));
}
