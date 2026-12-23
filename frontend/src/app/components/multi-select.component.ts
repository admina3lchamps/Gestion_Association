import { IconComponent } from './icon.component';
import { Component, ElementRef, EventEmitter, HostListener, Input, Output, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';

/** Choix proposé : valeur (envoyée au parent) et libellé affiché. */
export interface MultiSelectOption<T = string | number> {
  value: T;
  label: string;
}

/**
 * Liste déroulante à cases à cocher : aucune case cochée = pas de filtre (« Tous »).
 * Les options doivent être un tableau stable (pas recréé à chaque cycle de détection).
 */
@Component({
  selector: 'app-multi-select',
  standalone: true,
  imports: [IconComponent, CommonModule],
  template: `
    <div class="ms" [class.open]="open">
      <button type="button" class="ms-toggle" [class.active]="selected.length > 0" (click)="open = !open"
              [attr.aria-expanded]="open" [attr.aria-label]="ariaLabel ? ariaLabel + ' : ' + summary : null">
        <span class="ms-text">{{ summary }}</span>
        <span class="ms-caret" aria-hidden="true"><app-icon class="sm" name="chev-down"></app-icon></span>
      </button>
      <!-- Cases à cocher natives : un groupe nommé (un « listbox » exigerait des enfants « option ») -->
      <div class="ms-panel" *ngIf="open" role="group" [attr.aria-label]="ariaLabel || 'Choix'">
        <label class="ms-option ms-all">
          <input type="checkbox" [checked]="selected.length === 0" (change)="clear()" />
          {{ allLabel }}
        </label>
        <label class="ms-option" *ngFor="let o of options; trackBy: trackValue">
          <input type="checkbox" [checked]="isSelected(o.value)" (change)="toggle(o.value)" />
          {{ o.label }}
        </label>
      </div>
    </div>
  `,
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [`
    .ms { position: relative; display: inline-block; }
    .ms-toggle {
      display: flex; align-items: center; justify-content: space-between; gap: 0.5rem;
      min-width: 150px; max-width: 240px; padding: 0 0.75rem;
      background: var(--surface); border: 1px solid var(--border); border-radius: var(--radius-sm); min-height: var(--control-h, 38px);
      font: inherit; font-size: 0.81rem; font-weight: 600; color: var(--muted); cursor: pointer;
    }
    .ms-toggle:hover { border-color: var(--primary); }
    /* Filtre choisi : le même aspect que les autres filtres de l'application (redesign.css, « Filtre choisi ») */
    .ms-toggle.active { border-color: var(--primary); background: var(--primary-soft); color: var(--primary-text); }
    .ms-text { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .ms-caret { color: var(--muted); font-size: 0.75rem; }
    .ms-panel {
      position: absolute; top: calc(100% + 4px); left: 0; z-index: 50;
      min-width: 100%; max-width: 320px; max-height: 320px; overflow-y: auto;
      border: 1px solid var(--border); border-radius: 8px;
      box-shadow: 0 8px 24px rgba(15, 23, 42, 0.15); padding: 0.3rem 0;
    }
    .ms-option {
      display: flex; align-items: center; gap: 0.5rem; padding: 0.35rem 0.75rem;
      font-size: 0.85rem; white-space: nowrap; cursor: pointer;
    }
    .ms-option:hover { background: var(--surface-2); }
    .ms-all { border-bottom: 1px solid var(--border); font-weight: 600; }
    :host-context(.compact) .ms-toggle { padding: 0.22rem 0.45rem; font-size: 0.8rem; min-width: 130px; }
    :host-context(.compact) .ms-option { padding: 0.25rem 0.6rem; }
    @media (max-width: 768px) {
      .ms, .ms-toggle { width: 100%; max-width: none; }
      .ms-panel {
        left: auto; right: 0;
        width: min(calc(100vw - 36px), 380px); max-width: calc(100vw - 36px);
        display: grid; grid-template-columns: repeat(auto-fill, minmax(9.5rem, 1fr));
        align-items: stretch;
      }
      .ms-option {
        display: flex; align-items: center; gap: 0.45rem;
        padding: 0.5rem 0.6rem; font-size: 0.88rem;
        white-space: normal; line-height: 1.25; min-width: 0; overflow-wrap: anywhere;
      }
      .ms-option input[type='checkbox'] { flex: 0 0 auto; margin: 0; }
      .ms-all { grid-column: 1 / -1; }
    }
  `]
})
export class MultiSelectComponent<T extends string | number = string | number> {
  /** Choix proposés (tableau stable, voir ci-dessus) */
  @Input() options: MultiSelectOption<T>[] = [];
  /** Valeurs cochées (liste vide : pas de filtre) */
  @Input() selected: T[] = [];
  /** Libellé du bouton quand rien n'est coché */
  @Input() allLabel = 'Tous';
  /** Libellé lu par les lecteurs d'écran */
  @Input() ariaLabel = '';
  /** Nouvelle sélection, à chaque case cochée ou décochée (liaison [(selected)] possible) */
  @Output() selectedChange = new EventEmitter<T[]>();

  open = false;

  constructor(private host: ElementRef<HTMLElement>) {}

  get summary(): string {
    if (this.selected.length === 0) {
      return this.allLabel;
    }
    if (this.selected.length === 1) {
      return this.options.find((o) => o.value === this.selected[0])?.label ?? '1 sélectionné';
    }
    return `${this.selected.length} sélectionnés`;
  }

  isSelected(value: T): boolean {
    return this.selected.includes(value);
  }

  toggle(value: T): void {
    const next = this.isSelected(value) ? this.selected.filter((v) => v !== value) : [...this.selected, value];
    // Tout cocher revient à ne pas filtrer
    this.selectedChange.emit(next.length === this.options.length ? [] : next);
  }

  clear(): void {
    this.selectedChange.emit([]);
  }

  trackValue(_index: number, option: MultiSelectOption<T>): T {
    return option.value;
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
}
