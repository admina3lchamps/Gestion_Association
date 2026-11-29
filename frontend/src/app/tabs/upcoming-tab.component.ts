import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { PersonComponent } from '../components/person.component';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { TasksService } from '../services/tasks.service';
import { MyTasksService } from '../services/my-tasks.service';
import { DetailService } from '../services/detail.service';
import { TaskFiltersComponent } from './task-filters.component';
import { OnlyMineComponent } from './only-mine.component';

/**
 * Onglet « À venir » : tâches non faites par date, en retard d'abord (mêmes filtres que le Planning, sans « Fait »).
 * Posé sur <section class="panel" app-upcoming-tab>. Données : TasksService.upcomingTasks ; clic : fiche détaillée.
 */
@Component({
  selector: 'section[app-upcoming-tab]',
  standalone: true,
  imports: [PersonComponent, CommonModule, FormsModule, TaskFiltersComponent, OnlyMineComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './upcoming-tab.component.html'
})
export class UpcomingTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly tasks = inject(TasksService);
  protected readonly detail = inject(DetailService);
  private readonly myTasks = inject(MyTasksService);

  /** Fin du message de la liste vide : ce qui la vide (case « Mes tâches », filtres de la barre). */
  get emptyFor(): string {
    if (this.myTasks.onlyMine && this.myTasks.myMemberName) {
      return this.tasks.hasActiveFilters ? ' pour vous avec ces filtres' : ' pour vous';
    }
    return this.tasks.hasActiveFilters ? ' pour ces filtres' : '';
  }
}
