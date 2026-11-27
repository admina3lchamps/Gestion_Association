import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { TasksService } from '../services/tasks.service';
import { IconComponent } from '../components/icon.component';
import { AutoGrowDirective } from '../components/auto-grow.directive';

/**
 * Fenêtre « Nouvelle tâche » (onglet Planning) : formulaire TasksService.newTask, enregistré par
 * TasksService.submitNewTask (POST /api/tasks). Posé sur <div class="modal-backdrop" app-add-task-dialog>.
 */
@Component({
  selector: 'div[app-add-task-dialog]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, AutoGrowDirective],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './add-task-dialog.component.html'
})
export class AddTaskDialogComponent {
  protected readonly state = inject(AppStateService);
  protected readonly tasks = inject(TasksService);
}
