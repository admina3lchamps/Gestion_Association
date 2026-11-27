import { Component, Input, inject, ChangeDetectionStrategy } from '@angular/core';
import { PlanningTask } from '../models/planning.models';
import { TasksService } from '../services/tasks.service';
import { MenuOption, MenuSelectComponent } from './menu-select.component';

/** Pastille de statut d'une tâche (« En retard » si la date est passée) ; un clic ouvre le choix du statut si elle est modifiable. */
@Component({
  selector: 'app-status',
  standalone: true,
  imports: [MenuSelectComponent],
  template: `<app-menu-select kind="status" ariaLabel="Statut" [options]="statuses" [value]="task.status" [label]="label" [tone]="tone"
                              [disabled]="!tasks.canEdit(task)" (picked)="tasks.setStatus(task, $event)"></app-menu-select>`,
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [`:host { display: inline-flex; }`]
})
export class StatusChipComponent {
  @Input({ required: true }) task!: PlanningTask;
  protected readonly tasks = inject(TasksService);

  readonly statuses: MenuOption[] = [
    { value: 'À faire', tone: 'todo' }, { value: 'En cours', tone: 'prog' }, { value: 'Fait', tone: 'done' }
  ];

  get tone(): string {
    return this.tasks.isLate(this.task) ? 'late' : this.task.status === 'Fait' ? 'done' : this.task.status === 'En cours' ? 'prog' : 'todo';
  }

  get label(): string {
    return this.tasks.isLate(this.task) ? 'En retard' : this.task.status;
  }
}
