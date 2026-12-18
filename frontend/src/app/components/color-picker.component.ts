import { Component, ElementRef, EventEmitter, HostListener, Input, OnDestroy, Output, ViewChild, forwardRef, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ControlValueAccessor, NG_VALUE_ACCESSOR } from '@angular/forms';

/** Couleur du Jour J : même teinte que la couleur des tâches, plus foncée (même calcul que le serveur). */
function dayJColor(taskColor: string): string {
  const m = /^#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(taskColor ?? '');
  if (!m) {
    return taskColor;
  }
  const [r, g, b] = [m[1], m[2], m[3]].map((x) => parseInt(x, 16) / 255);
  const max = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  const l = (max + min) / 2;
  let h = 0;
  let s = 0;
  if (max !== min) {
    const d = max - min;
    s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
    if (max === r) h = ((g - b) / d + (g < b ? 6 : 0)) / 6;
    else if (max === g) h = ((b - r) / d + 2) / 6;
    else h = ((r - g) / d + 4) / 6;
  }
  return hslToHex(h, s === 0 ? 0 : Math.min(1, Math.max(s, 0.45)), l * 0.6);
}

function hslToHex(h: number, s: number, l: number): string {
  const hue = (p: number, q: number, t: number) => {
    if (t < 0) t += 1;
    if (t > 1) t -= 1;
    if (t < 1 / 6) return p + (q - p) * 6 * t;
    if (t < 1 / 2) return q;
    if (t < 2 / 3) return p + (q - p) * (2 / 3 - t) * 6;
    return p;
  };
  let r = l, g = l, b = l;
  if (s !== 0) {
    const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
    const p = 2 * l - q;
    r = hue(p, q, h + 1 / 3);
    g = hue(p, q, h);
    b = hue(p, q, h - 1 / 3);
  }
  // Arrondi « au demi supérieur » comme Math.round de Java
  const hex = (x: number) => Math.floor(x * 255 + 0.5).toString(16).padStart(2, '0').toUpperCase();
  return `#${hex(r)}${hex(g)}${hex(b)}`;
}

/** Palette : 18 teintes × 4 nuances (des plus claires aux plus soutenues) + gris. */
const PALETTE: string[][] = (() => {
  const rows: string[][] = [];
  for (const [s, l] of [[0.85, 0.88], [0.75, 0.78], [0.7, 0.66], [0.65, 0.55]]) {
    const row: string[] = [];
    for (let i = 0; i < 18; i++) {
      row.push(hslToHex(i / 18, s, l));
    }
    rows.push(row);
  }
  rows.push(['#FFFFFF', '#F2F2F2', '#E0E0E0', '#CCCCCC', '#B8B8B8', '#A3A3A3', '#8F8F8F', '#7A7A7A', '#666666',
    '#FFF2CC', '#FCE4D6', '#E2EFDA', '#DDEBF7', '#EDE2F6', '#9DC3E6', '#F4B183', '#A9D18E', '#FFD966']);
  return rows;
})();

/**
 * Choix de la couleur des tâches d'un événement dans une large palette, avec l'aperçu de la couleur du Jour J calculée automatiquement.
 */
@Component({
  selector: 'app-color-picker',
  standalone: true,
  imports: [CommonModule],
  providers: [{ provide: NG_VALUE_ACCESSOR, useExisting: forwardRef(() => ColorPickerComponent), multi: true }],
  template: `
    <button #trigger type="button" class="cp-trigger" [class.compact]="compact" (click)="toggle()" [disabled]="disabled"
            [attr.aria-expanded]="open" aria-haspopup="dialog" title="Couleur des tâches et du Jour J">
      <span class="cp-swatch" [style.background]="value"></span>
      <span class="cp-swatch cp-dayj" [style.background]="dayJ"></span>
    </button>
    <div #panel class="cp-panel" *ngIf="open" role="dialog" aria-label="Choisir la couleur des tâches"
         (click)="$event.stopPropagation()">
      <div class="cp-grid">
        <ng-container *ngFor="let row of palette">
          <button type="button" *ngFor="let c of row" class="cp-cell" [style.background]="c" [class.selected]="c === value"
                  [attr.aria-label]="'Couleur ' + c" [attr.aria-pressed]="c === value" (click)="choose(c)"></button>
        </ng-container>
      </div>
      <div class="cp-preview">
        <span class="cp-label"><span class="cp-swatch" [style.background]="value"></span>Tâches</span>
        <span class="cp-label"><span class="cp-swatch" [style.background]="dayJ"></span>Jour&nbsp;J</span>
        <span class="cp-note">Jour&nbsp;J calculé automatiquement</span>
      </div>
    </div>
  `,
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [`
    :host { display: inline-block; }
    .cp-trigger {
      display: inline-flex; align-items: center; gap: 0.35rem; padding: 0.2rem 0.4rem;
      border: 1px solid var(--border); border-radius: 6px; background: var(--surface); cursor: pointer; font: inherit;
      font-size: 0.8rem; color: inherit; min-height: 2rem;
    }
    .cp-trigger:disabled { cursor: not-allowed; opacity: 0.85; }
    .cp-swatch { display: inline-block; width: 1.6rem; height: 1.25rem; border-radius: 4px; border: 1px solid rgba(0,0,0,0.2); }
    .cp-trigger:not(.compact) .cp-swatch { width: 2.2rem; height: 1.5rem; }
    .cp-dayj { width: 0.9rem !important; }
    .cp-panel {
      position: fixed; z-index: 1000; width: 19.5rem; max-width: calc(100vw - 16px); max-height: calc(100dvh - 16px); overflow: auto;
      color: var(--text); border: 1px solid var(--border); border-radius: var(--radius);
      box-shadow: var(--shadow-lg); padding: 0.55rem;
    }
    .cp-grid { display: grid; grid-template-columns: repeat(18, 1fr); gap: 2px; }
    .cp-cell { aspect-ratio: 1; min-width: 0; padding: 0; border: 1px solid rgba(0,0,0,0.12); border-radius: 3px; cursor: pointer; }
    .cp-cell:hover { transform: scale(1.25); position: relative; z-index: 1; }
    .cp-cell.selected { outline: 2px solid var(--text); outline-offset: 1px; }
    .cp-preview { display: flex; flex-wrap: wrap; align-items: center; gap: 0.4rem; margin-top: 0.5rem; font-size: 0.78rem; }
    .cp-label { display: inline-flex; align-items: center; gap: 0.3em; font-weight: 700; }
    .cp-preview .cp-swatch { width: 1.25em; height: 1.25em; border-color: var(--border-strong); }
    .cp-note { flex: 1 1 8rem; color: var(--muted); overflow-wrap: anywhere; }
  `]
})
export class ColorPickerComponent implements ControlValueAccessor, OnDestroy {
  /** Affichage réduit (cellule de tableau) : pastilles seulement */
  @Input() compact = false;
  /** Émis après un choix de l'utilisateur (équivalent de l'événement « change ») */
  @Output() colorChange = new EventEmitter<string>();

  @ViewChild('trigger') private trigger?: ElementRef<HTMLButtonElement>;
  private popup?: HTMLElement;

  @ViewChild('panel') set panel(ref: ElementRef<HTMLElement> | undefined) {
    this.popup = ref?.nativeElement;
    this.position();
  }

  readonly palette = PALETTE;
  value = '#9DC3E6';
  disabled = false;
  open = false;

  private onChange: (value: string) => void = () => undefined;
  private onTouched: () => void = () => undefined;

  /** Défilement de n'importe quel conteneur (phase de capture) : le panneau suit le bouton. */
  private readonly onAnyScroll = () => this.onViewportChange();

  constructor(private host: ElementRef<HTMLElement>) {
    window.addEventListener('scroll', this.onAnyScroll, true);
  }

  ngOnDestroy(): void {
    window.removeEventListener('scroll', this.onAnyScroll, true);
  }

  get dayJ(): string {
    return dayJColor(this.value);
  }

  toggle(): void {
    this.open = !this.open;
  }

  /** La taille de la palette dépend du texte : la mesurer une fois affichée, comme le calendrier. */
  private position(): void {
    const r = this.trigger?.nativeElement.getBoundingClientRect();
    const panel = this.popup;
    if (!r || !panel) {
      return;
    }
    const rightmost = document.documentElement.clientWidth - panel.offsetWidth - 8;
    const lowest = window.innerHeight - panel.offsetHeight - 8;
    const top = r.bottom + 4 <= lowest ? r.bottom + 4 : r.top - panel.offsetHeight - 4;
    panel.style.left = `${Math.max(8, Math.min(r.left, rightmost))}px`;
    panel.style.top = `${Math.max(8, Math.min(top, lowest))}px`;
  }

  choose(color: string): void {
    const c = (color ?? '').toUpperCase();
    if (!/^#[0-9A-F]{6}$/.test(c)) {
      return;
    }
    this.open = false;
    this.onTouched();
    if (c !== this.value) {
      this.value = c;
      this.onChange(c);
      this.colorChange.emit(c);
    }
  }

  @HostListener('document:click', ['$event'])
  onDocumentClick(event: MouseEvent): void {
    if (this.open && !this.host.nativeElement.contains(event.target as Node)) {
      this.open = false;
    }
  }

  @HostListener('document:keydown.escape')
  onEscape(): void {
    this.open = false;
  }

  @HostListener('window:resize')
  onViewportChange(): void {
    if (this.open) {
      this.position();
    }
  }

  writeValue(value: string | null): void {
    this.value = (value || '#9DC3E6').toUpperCase();
  }

  registerOnChange(fn: (value: string) => void): void {
    this.onChange = fn;
  }

  registerOnTouched(fn: () => void): void {
    this.onTouched = fn;
  }

  setDisabledState(disabled: boolean): void {
    this.disabled = disabled;
  }
}
