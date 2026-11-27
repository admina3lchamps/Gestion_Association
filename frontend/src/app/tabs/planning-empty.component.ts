import { Component, Input, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { AppStateService } from '../services/app-state.service';
import { TasksService } from '../services/tasks.service';
import { NavService } from '../services/nav.service';
import { IconComponent } from '../components/icon.component';

/**
 * Planning › Liste et › Chronologie : écran affiché quand aucun événement n'est à montrer. Il en dit la raison — saison
 * sans événement, événements tous terminés (masqués par défaut : puce « Terminés »), ou filtres qui ne retiennent rien.
 * Posé sur <div class="card empty" app-planning-empty icon="…">.
 */
@Component({
  selector: 'div[app-planning-empty]',
  standalone: true,
  imports: [CommonModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div class="empty-ill"><app-icon [name]="icon"></app-icon></div>
    <ng-container [ngSwitch]="reason">
      <ng-container *ngSwitchCase="'no-event'">
        <h3>Aucun événement pour cette saison</h3>
        <p *ngIf="canAddEvent">Créez un premier événement pour y ranger ses tâches.</p>
        <p *ngIf="!canAddEvent">Les tâches apparaissent ici, rangées par événement.</p>
        <button type="button" class="btn" *ngIf="canAddEvent" (click)="nav.go('bureau', 'events')">{{ nav.pathLabel('bureau', 'events') }}</button>
      </ng-container>
      <ng-container *ngSwitchCase="'all-done'">
        <h3>Tous les événements sont terminés</h3>
        <p>Les événements dont toutes les tâches sont faites sont masqués.</p>
        <button type="button" class="btn" (click)="tasks.toggleDoneEvents()">Afficher les événements terminés</button>
      </ng-container>
      <ng-container *ngSwitchDefault>
        <h3>Aucune tâche ne correspond</h3>
        <p>Modifiez ou effacez les filtres pour retrouver vos tâches.</p>
        <button type="button" class="btn" *ngIf="tasks.quickFilterCount > 0" (click)="tasks.clearQuickFilters()">Effacer les filtres</button>
      </ng-container>
    </ng-container>`
})
export class PlanningEmptyComponent {
  /** Icône de la vue (« calendar » pour la liste, « gantt » pour la chronologie) */
  @Input() icon = 'calendar';
  protected readonly state = inject(AppStateService);
  protected readonly tasks = inject(TasksService);
  protected readonly nav = inject(NavService);

  /**
   * Sans aucun filtre, un événement n'est absent du Planning que s'il est terminé : la liste vide vient alors de la
   * saison (aucun événement) ou de la puce « Terminés », pas d'un filtre à effacer.
   */
  get reason(): 'no-event' | 'all-done' | 'filters' {
    if (!this.state.dashboard?.events.length) {
      return 'no-event';
    }
    return this.tasks.quickFilterCount === 0 ? 'all-done' : 'filters';
  }

  /** La personne peut créer un événement (bureau, saison modifiable) et l'onglet des événements lui est proposé. */
  get canAddEvent(): boolean {
    return this.state.canEditSeasonBureau && this.nav.isVisible('bureau', 'events');
  }
}
