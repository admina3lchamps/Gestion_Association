import { Component, ElementRef, EventEmitter, HostListener, Input, Output, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { IconComponent } from './icon.component';
import { PersonComponent } from './person.component';

export interface MenuOption {
  value: string;
  /** Pastille de statut : todo, prog, done, cancel ou late */
  tone?: string;
}

const optionsOf = new WeakMap<string[], MenuOption[]>();

/**
 * Choix d'un menu de personnes à partir d'une liste de noms. Le même tableau est rendu tant que la liste des noms est
 * la même : un gabarit peut l'appeler à chaque passe sans recréer les lignes du menu.
 */
export function personOptions(names: string[]): MenuOption[] {
  let options = optionsOf.get(names);
  if (!options) {
    options = names.map((value) => ({ value }));
    optionsOf.set(names, options);
  }
  return options;
}

/**
 * Liste de choix de l'application (statut d'une tâche, responsable…) : un bouton qui affiche la valeur, et un menu
 * identique partout. Un seul menu ouvert à la fois ; il s'affiche au-dessus du bouton quand la place manque en dessous et
 * n'est jamais coupé par le cadre qui le contient (position calculée par rapport à la fenêtre).
 */
@Component({
  selector: 'app-menu-select',
  standalone: true,
  imports: [CommonModule, IconComponent, PersonComponent],
  template: `
    <button type="button" class="ms-btn" [ngClass]="kind === 'status' ? 'status ' + tone : 'pick-btn'" [class.pick-compact]="compact"
            [disabled]="disabled" (click)="toggle($event)"
            aria-haspopup="listbox" [attr.aria-expanded]="open"
            [attr.title]="compact ? ariaLabel + ' : ' + (value || 'non attribué') + (inactive ? ' (désactivé)' : '') : ariaLabel">
      <span class="visually-hidden">{{ ariaLabel }} : </span>
      <ng-container *ngIf="kind === 'status'"><span class="status-dot" aria-hidden="true"></span>{{ label || value }}</ng-container>
      <ng-container *ngIf="kind === 'person'"><app-person [name]="value" [compact]="compact" [inactive]="inactive"></app-person></ng-container>
      <app-icon class="sm pick-caret" name="chev-down" *ngIf="kind !== 'status' && !disabled && !compact"></app-icon>
    </button>
    <div class="popover pick-menu" *ngIf="open" role="listbox" [attr.aria-label]="ariaLabel" [style.top.px]="top" [style.left.px]="left"
         [style.maxHeight.px]="maxHeight" (click)="$event.stopPropagation()">
      <button type="button" class="menu-item" role="option" *ngFor="let o of options" [attr.aria-selected]="o.value === value"
              [class.selected]="o.value === value" (click)="pick(o)">
        <span class="status" [ngClass]="o.tone" *ngIf="kind === 'status'"><span class="status-dot" aria-hidden="true"></span>{{ o.value }}</span>
        <app-person *ngIf="kind === 'person'" [name]="o.value"></app-person>
        <app-icon class="sm pick-check" name="check" *ngIf="o.value === value"></app-icon>
      </button>
    </div>`,
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [`:host { display: inline-flex; min-width: 0; max-width: 100%; }`]
})
export class MenuSelectComponent {
  @Input({ required: true }) kind!: 'status' | 'person';
  @Input() options: MenuOption[] = [];
  @Input() value = '';
  /** Libellé et couleur affichés sur le bouton (statut : « En retard ») */
  @Input() label?: string;
  @Input() tone = '';
  @Input() disabled = false;
  @Input() ariaLabel = '';
  /** Personne réduite à sa pastille (le nom reste lu, et dans l'infobulle) : en-tête d'activité sur smartphone */
  @Input() compact = false;
  /** La personne affichée est un membre désactivé : son nom est suivi de « (désactivé) » ; le menu ne la propose plus */
  @Input() inactive = false;
  @Output() readonly picked = new EventEmitter<string>();

  private static current?: MenuSelectComponent;
  private readonly host = inject(ElementRef<HTMLElement>);
  open = false;
  top = 0;
  left = 0;
  maxHeight = 320;

  toggle(e: Event): void {
    e.stopPropagation();
    if (this.open) {
      this.close();
      return;
    }
    MenuSelectComponent.current?.close();
    MenuSelectComponent.current = this;
    // Place disponible : sous le bouton, sinon au-dessus ; jamais hors de la fenêtre
    const r = (this.host.nativeElement as HTMLElement).getBoundingClientRect();
    const wanted = Math.min(320, this.options.length * 40 + 14);
    const below = window.innerHeight - r.bottom - 12;
    const above = r.top - 12;
    const up = below < wanted && above > below;
    this.maxHeight = Math.max(120, Math.min(wanted, up ? above : below));
    this.top = up ? r.top - this.maxHeight - 4 : r.bottom + 4;
    const width = this.kind === 'status' ? 170 : 240;
    this.left = Math.max(8, Math.min(r.left, window.innerWidth - width - 8));
    this.open = true;
  }

  pick(o: MenuOption): void {
    this.close();
    if (o.value !== this.value) {
      this.picked.emit(o.value);
    }
  }

  close(): void {
    this.open = false;
    if (MenuSelectComponent.current === this) {
      MenuSelectComponent.current = undefined;
    }
  }

  @HostListener('document:click')
  @HostListener('document:keydown.escape')
  @HostListener('window:resize')
  onOutside(): void {
    if (this.open) {
      this.close();
    }
  }

  /** Défilement de la page (pas celui du menu lui-même) : le menu, placé par rapport à la fenêtre, se ferme. */
  @HostListener('window:scroll')
  onScroll(): void {
    this.onOutside();
  }
}
