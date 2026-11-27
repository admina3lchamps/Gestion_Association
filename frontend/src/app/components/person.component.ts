import { Component, Input, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { initialsOf } from '../utils/text';

const UNASSIGNED = ['', 'à définir', 'a definir', 'non attribué'];

/** Teinte stable déduite du nom (pastille d'initiales). */
export function hueOf(name: string): number {
  let h = 0;
  for (const c of name) {
    h = (h * 31 + c.charCodeAt(0)) % 360;
  }
  return h;
}

/** Personne : pastille d'initiales colorée et nom ; « Non attribué » en rouge si personne n'est désigné. */
@Component({
  selector: 'app-person',
  standalone: true,
  imports: [CommonModule],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <span class="person" [class.unassigned]="unassigned">
      <span class="avatar sm" [class.none]="unassigned" [style.--h]="hue" aria-hidden="true">{{ unassigned ? '?' : initials }}</span>
      <span class="person-name" *ngIf="!compact">{{ unassigned ? 'Non attribué' : name }}</span>
      <span class="visually-hidden" *ngIf="compact">{{ unassigned ? 'Non attribué' : name }}</span>
    </span>`
})
export class PersonComponent {
  @Input() name?: string | null;
  /** Pastille seule (le nom reste lu par les lecteurs d'écran) */
  @Input() compact = false;

  get unassigned(): boolean {
    return UNASSIGNED.includes((this.name ?? '').trim().toLowerCase());
  }

  get initials(): string {
    return initialsOf(this.name);
  }

  get hue(): number {
    return hueOf(this.name ?? '');
  }
}
