import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { TasksService } from '../services/tasks.service';
import { MultiSelectComponent } from '../components/multi-select.component';

/**
 * Filtres à choix multiples communs aux onglets Planning et À venir (événement, responsable, statut, recherche) :
 * TasksService. Posé sur <div class="filters" app-task-filters>.
 */
@Component({
  selector: 'div[app-task-filters]',
  standalone: true,
  imports: [CommonModule, FormsModule, MultiSelectComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './task-filters.component.html'
})
export class TaskFiltersComponent {
  protected readonly state = inject(AppStateService);
  protected readonly tasks = inject(TasksService);
}
