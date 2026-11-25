import { Component, ElementRef, EventEmitter, HostListener, Input, Output, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { IconComponent } from './icon.component';
import { PersonComponent } from './person.component';

export interface MenuOption {
  value: string;
  label?: string;
  /** Pastille de statut : todo, prog, done ou late */
  tone?: string;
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
    <button type="button" class="ms-btn" [ngClass]="kind === 'status' ? 'status ' + tone : 'pick-btn'" [disabled]="disabled" (click)="toggle($event)"
            aria-haspopup="listbox" [attr.aria-expanded]="open" [attr.title]="ariaLabel">
      <span class="visually-hidden">{{ ariaLabel }} : </span>
      <ng-container *ngIf="kind === 'status'"><span class="status-dot" aria-hidden="true"></span>{{ label || value }}</ng-container>
      <ng-container *ngIf="kind === 'person'"><app-person [name]="value"></app-person></ng-container>
      <ng-container *ngIf="kind === 'text'"><span class="pick-text">{{ label || value }}</span></ng-container>
      <app-icon class="sm pick-caret" name="chev-down" *ngIf="kind !== 'status' && !disabled"></app-icon>
    </button>
    <div class="popover pick-menu" *ngIf="open" role="listbox" [attr.aria-label]="ariaLabel" [style.top.px]="top" [style.left.px]="left"
         [style.maxHeight.px]="maxHeight" (click)="$event.stopPropagation()">
      <button type="button" class="menu-item" role="option" *ngFor="let o of options" [attr.aria-selected]="o.value === value"
              [class.selected]="o.value === value" (click)="pick(o)">
        <span class="status" [ngClass]="o.tone" *ngIf="kind === 'status'"><span class="status-dot" aria-hidden="true"></span>{{ o.label || o.value }}</span>
        <app-person *ngIf="kind === 'person'" [name]="o.value"></app-person>
        <span *ngIf="kind === 'text'">{{ o.label || o.value }}</span>
        <app-icon class="sm pick-check" name="check" *ngIf="o.value === value"></app-icon>
      </button>
    </div>`,
  styles: [`:host { display: inline-flex; min-width: 0; max-width: 100%; }`]
})
export class MenuSelectComponent {
  @Input() kind: 'status' | 'person' | 'text' = 'text';
  @Input() options: MenuOption[] = [];
  @Input() value = '';
  /** Libellé et couleur affichés sur le bouton (statut : « En retard ») */
  @Input() label?: string;
  @Input() tone = '';
  @Input() disabled = false;
  @Input() ariaLabel = '';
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
