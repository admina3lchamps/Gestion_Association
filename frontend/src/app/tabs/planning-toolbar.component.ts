import { Component, Input, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { AppStateService } from '../services/app-state.service';
import { TasksService } from '../services/tasks.service';
import { IconComponent } from '../components/icon.component';
import { TaskFiltersComponent } from './task-filters.component';
import { OnlyMineComponent } from './only-mine.component';
import { AppearanceService } from '../services/appearance.service';

/**
 * Barre d'outils commune aux vues du Planning (liste, chronologie, tableau) : les mêmes filtres que « À venir » (événement,
 * responsable, statut, recherche ; repliés sous « Filtres » sur smartphone), « Mes tâches », filtres rapides et « Nouvelle tâche ».
 */
@Component({
  selector: 'div[app-planning-toolbar]',
  standalone: true,
  imports: [CommonModule, IconComponent, TaskFiltersComponent, OnlyMineComponent],
  template: `
    <div class="toolbar">
      <button type="button" class="filters-toggle" *ngIf="appearance.isMobile" (click)="tasks.filtersOpen = !tasks.filtersOpen"
              [class.has-filters]="tasks.activeFilterCount > 0" [attr.aria-expanded]="tasks.filtersOpen">
        🔍 Filtres<span *ngIf="tasks.activeFilterCount > 0">&nbsp;({{ tasks.activeFilterCount }})</span><span class="ft-caret"> {{ tasks.filtersOpen ? '▴' : '▾' }}</span>
      </button>
      <div class="filters" *ngIf="!appearance.isMobile || tasks.filtersOpen" app-task-filters></div>
      <div class="toolbar-right">
        <div class="chips" role="group" aria-label="Filtres rapides">
          <button type="button" class="chip" [class.on]="tasks.onlyLate" [attr.aria-pressed]="tasks.onlyLate" (click)="tasks.onlyLate = !tasks.onlyLate">
            En retard <span class="n">{{ tasks.lateCount }}</span></button>
          <button type="button" class="chip" [class.on]="tasks.onlyUnassigned" [attr.aria-pressed]="tasks.onlyUnassigned" (click)="tasks.onlyUnassigned = !tasks.onlyUnassigned">
            Non attribuées <span class="n">{{ tasks.unassignedCount }}</span></button>
          <label class="toggle-gantt only-mine" app-only-mine></label>
          <button type="button" class="chip" [class.on]="tasks.showDoneEvents" [attr.aria-pressed]="tasks.showDoneEvents" (click)="tasks.showDoneEvents = !tasks.showDoneEvents"
                  title="Afficher aussi les activités dont toutes les tâches sont faites">Terminées <span class="n">{{ tasks.doneEventCount }}</span></button>
        </div>
        <span class="toolbar-btns">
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
  /** Bouton « Tout replier / déplier » (vue en liste) */
  @Input() collapsible = false;
  protected readonly state = inject(AppStateService);
  protected readonly tasks = inject(TasksService);
  protected readonly appearance = inject(AppearanceService);
}
