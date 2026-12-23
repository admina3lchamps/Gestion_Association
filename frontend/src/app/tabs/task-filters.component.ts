import { IconComponent } from '../components/icon.component';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { NavService } from '../services/nav.service';
import { TasksService } from '../services/tasks.service';
import { MultiSelectComponent } from '../components/multi-select.component';

/**
 * Filtres à choix multiples communs aux onglets Planning et À venir (événement, responsable, statut, recherche) :
 * TasksService. Posé sur <div class="filters" app-task-filters>.
 */
@Component({
  selector: 'div[app-task-filters]',
  standalone: true,
  imports: [IconComponent, CommonModule, FormsModule, MultiSelectComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './task-filters.component.html'
})
export class TaskFiltersComponent {
  private readonly nav = inject(NavService);
  protected get upcomingList(): boolean {
    return this.nav.currentSub?.key === 'planning:upcoming' && !this.nav.boardView;
  }
  protected readonly tasks = inject(TasksService);
}
