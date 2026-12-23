import { PluralPipe } from '../components/plural.pipe';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { GymService } from '../services/gym.service';
import { IconComponent } from '../components/icon.component';
import { DateInputComponent } from '../components/date-input.component';
import { KeepUnitsPipe } from '../components/keep-units.pipe';

/**
 * Onglet « Gym » (bureau et administrateurs) : participants et paiements, calendrier des séances.
 * Posé sur <section class="panel" app-gym-tab> ; données et actions : GymService.
 */
@Component({
  selector: 'section[app-gym-tab]',
  host: { class: 'panel' },
  standalone: true,
  imports: [PluralPipe, CommonModule, FormsModule, IconComponent, DateInputComponent, KeepUnitsPipe],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './gym-tab.component.html'
})
export class GymTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly gym = inject(GymService);

  private swipeStart?: { x: number; y: number; time: number };

  trackById(_: number, item: { id: number }): number {
    return item.id;
  }

  trackMonth(_: number, month: { label: string }): string {
    return month.label;
  }

  /** Fiche d'un participant : glissement gauche / droite pour passer au suivant (si l'option est activée). */
  onSwipeStart(e: TouchEvent): void {
    const field = (e.target as HTMLElement | null)?.closest('input, textarea, select');
    const editing = !!field && field === document.activeElement;
    this.swipeStart = this.appearance.detailSwipe && e.touches.length === 1 && !editing && this.gym.editingParticipantId != null
      ? { x: e.touches[0].clientX, y: e.touches[0].clientY, time: Date.now() }
      : undefined;
  }

  onSwipeEnd(e: TouchEvent): void {
    const start = this.swipeStart;
    this.swipeStart = undefined;
    if (!start || e.changedTouches.length === 0) {
      return;
    }
    const dx = e.changedTouches[0].clientX - start.x;
    const dy = e.changedTouches[0].clientY - start.y;
    if (Math.abs(dx) < 70 || Math.abs(dx) < 2 * Math.abs(dy) || Date.now() - start.time > 800) {
      return;
    }
    this.gym.openSibling(dx < 0 ? 1 : -1);
  }
}
