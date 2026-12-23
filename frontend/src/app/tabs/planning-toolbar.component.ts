import { Component, Input, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { AppStateService } from '../services/app-state.service';
import { TasksService } from '../services/tasks.service';
import { IconComponent } from '../components/icon.component';
import { TaskFiltersComponent } from './task-filters.component';
import { OnlyMineComponent } from './only-mine.component';
import { AppearanceService } from '../services/appearance.service';

/**
 * Barre d'outils commune aux vues du Planning (liste, chronologie, tableau, « À venir ») : mêmes filtres (événement,
 * responsable, statut, recherche ; repliés sous « Filtres » sur smartphone), « Mes tâches », filtres rapides et « Nouvelle tâche ».
 * Puce « Terminés » (événements dont toutes les tâches sont faites, masqués par défaut) : TasksService.doneEventsShown.
 */
@Component({
  selector: 'div[app-planning-toolbar]',
  standalone: true,
  imports: [CommonModule, IconComponent, TaskFiltersComponent, OnlyMineComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div class="toolbar">
      <button type="button" class="filters-toggle" *ngIf="appearance.isMobile" (click)="tasks.filtersOpen = !tasks.filtersOpen"
              [class.has-filters]="tasks.activeFilterCount > 0" [attr.aria-expanded]="tasks.filtersOpen">
        <app-icon class="sm" name="filter"></app-icon>Filtres<span *ngIf="tasks.activeFilterCount > 0">({{ tasks.activeFilterCount }})</span>
        <app-icon class="sm" [name]="tasks.filtersOpen ? 'chev-up' : 'chev-down'"></app-icon>
      </button>
      <div class="filters" *ngIf="!appearance.isMobile || tasks.filtersOpen" app-task-filters></div>
      <div class="toolbar-right">
        <label *ngIf="upcoming" class="toggle-gantt only-mine" app-only-mine></label>
        <div *ngIf="!upcoming" class="chips" role="group" aria-label="Filtres rapides">
          <button type="button" class="chip" [class.on]="tasks.onlyLate" [attr.aria-pressed]="tasks.onlyLate" (click)="tasks.onlyLate = !tasks.onlyLate">
            En retard <span class="n">{{ tasks.lateCount }}</span></button>
          <button type="button" class="chip" [class.on]="tasks.onlyUnassigned" [attr.aria-pressed]="tasks.onlyUnassigned" (click)="tasks.onlyUnassigned = !tasks.onlyUnassigned">
            Non attribuées <span class="n">{{ tasks.unassignedCount }}</span></button>
          <!-- Seulement s'il y en a (ou si le filtre est posé) : tâches à faire encore confiées à un membre désactivé -->
          <button type="button" class="chip" *ngIf="tasks.inactiveCount > 0 || tasks.onlyInactive" [class.on]="tasks.onlyInactive"
                  [attr.aria-pressed]="tasks.onlyInactive" (click)="tasks.onlyInactive = !tasks.onlyInactive"
                  title="Tâches à faire encore confiées à un membre désactivé">
            Membre désactivé <span class="n">{{ tasks.inactiveCount }}</span></button>
          <label class="toggle-gantt only-mine" app-only-mine></label>
          <!-- Événement terminé choisi dans le filtre « Événement » : affiché d'office, puce cochée et inactive -->
          <button type="button" class="chip" [class.on]="tasks.doneEventsShown" [class.locked]="tasks.doneEventPicked"
                  [attr.aria-pressed]="tasks.doneEventsShown" [attr.aria-disabled]="tasks.doneEventPicked ? 'true' : null" (click)="tasks.toggleDoneEvents()"
                  [title]="tasks.doneEventPicked ? 'Toujours affiché : un événement terminé est choisi dans le filtre «&nbsp;Événement&nbsp;»'
                    : 'Afficher aussi les événements dont toutes les tâches sont faites'">
            <app-icon class="sm" name="lock" *ngIf="tasks.doneEventPicked"></app-icon>Terminés <span class="n">{{ tasks.doneEventCount }}</span></button>
        </div>
        <span *ngIf="!upcoming" class="toolbar-btns">
          <ng-content select="[tb-extra]"></ng-content>
          <button type="button" class="btn collapse-all" *ngIf="collapsible" (click)="tasks.setAllCollapsed(tasks.allExpanded)">
            <app-icon class="sm" [name]="tasks.allExpanded ? 'chev-right' : 'chev-down'"></app-icon>{{ tasks.allExpanded ? 'Tout replier' : 'Tout déplier' }}</button>
          <button type="button" class="btn primary new-task" *ngIf="state.canEditSeason" (click)="tasks.showAddTaskModal = true">
            <app-icon class="sm" name="plus"></app-icon>Nouvelle tâche</button>
        </span>
      </div>
    </div>`

})
export class PlanningToolbarComponent {
  @Input() upcoming = false;
  /** Bouton « Tout replier / déplier » (liste et chronologie) */
  @Input() collapsible = false;
  protected readonly state = inject(AppStateService);
  protected readonly tasks = inject(TasksService);
  protected readonly appearance = inject(AppearanceService);
}
