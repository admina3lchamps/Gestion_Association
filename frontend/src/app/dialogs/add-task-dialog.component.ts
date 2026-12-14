import { Component, inject, ChangeDetectionStrategy, OnDestroy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { PersonSelectComponent } from '../components/person-select.component';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { TasksService } from '../services/tasks.service';
import { IconComponent } from '../components/icon.component';
import { AutoGrowDirective } from '../components/auto-grow.directive';
import { CalendarPopupComponent } from '../components/calendar-popup.component';

/**
 * Fenêtre « Nouvelle tâche » (onglet Planning) : formulaire TasksService.newTask, enregistré par
 * TasksService.submitNewTask (POST /api/tasks). Posé sur <div class="modal-backdrop" app-add-task-dialog>.
 */
@Component({
  selector: 'div[app-add-task-dialog]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, CalendarPopupComponent, AutoGrowDirective, PersonSelectComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './add-task-dialog.component.html'
})
export class AddTaskDialogComponent implements OnDestroy {
  protected readonly state = inject(AppStateService);
  protected readonly tasks = inject(TasksService);

  /** Fenêtre fermée calendrier ouvert (retour du téléphone) : il ne se rouvrira pas avec elle (même `newTask`). */
  ngOnDestroy(): void {
    if (this.tasks.taskCalendarDraft === this.tasks.newTask) {
      this.tasks.closeTaskCalendar();
    }
  }
}
