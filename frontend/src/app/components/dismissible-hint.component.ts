import { Component, Input, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { IconComponent } from './icon.component';
import { localPrefs } from '../utils/storage';

/**
 * Message d'information que la personne peut fermer (croix en haut à droite) : il ne s'affiche alors plus sur cet
 * appareil (réglage « hint.<key> » de utils/storage).
 */
@Component({
  selector: 'app-dismissible-hint',
  standalone: true,
  imports: [CommonModule, IconComponent],
  template: `
    <div class="hint-box dismissible" *ngIf="!closed" role="note">
      <app-icon class="sm" name="lock"></app-icon><span><ng-content></ng-content></span>
      <button type="button" class="icon-btn hint-x" (click)="close()" title="Ne plus afficher ce message" aria-label="Ne plus afficher ce message">
        <app-icon class="sm" name="x"></app-icon></button>
    </div>`,
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [`:host { display: block; flex: 1 1 100%; }`]
})
export class DismissibleHintComponent {
  /** Identifiant du message (mémorisation de sa fermeture) */
  @Input({ required: true }) key!: string;
  private closedKey?: string;
  private closedValue = false;

  get closed(): boolean {
    if (this.closedKey !== this.key) {
      this.closedKey = this.key;
      this.closedValue = localPrefs.get(`hint.${this.key}`) === '1';
    }
    return this.closedValue;
  }

  close(): void {
    this.closedValue = true;
    localPrefs.set(`hint.${this.key}`, '1');
  }
}
