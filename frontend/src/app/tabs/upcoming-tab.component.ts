import { Component, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { TasksService } from '../services/tasks.service';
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
  imports: [CommonModule, FormsModule, TaskFiltersComponent, OnlyMineComponent],
  templateUrl: './upcoming-tab.component.html'
})
export class UpcomingTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly tasks = inject(TasksService);
  protected readonly detail = inject(DetailService);
}
