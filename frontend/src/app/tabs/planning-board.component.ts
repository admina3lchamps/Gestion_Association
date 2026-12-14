import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { AppStateService } from '../services/app-state.service';
import { TasksService, EventTaskGroup } from '../services/tasks.service';
import { DetailService } from '../services/detail.service';
import { PlanningToolbarComponent } from './planning-toolbar.component';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { StatusChipComponent } from '../components/status-chip.component';
import { PlanningTask } from '../models/planning.models';
import { relativeDayLabel, todayIso } from '../utils/dates';
import { TASK_STATUSES, isTaskCancelled, isTaskClosed, taskStatusTone } from '../utils/task-status';

interface Column {
  status: string;
  tone: string;
  cards: PlanningTask[];
}

/**
 * Planning › Tableau : quatre colonnes (À faire, En cours, Fait, Annulé). Une carte se glisse d'une colonne à l'autre pour
 * changer de statut ; au clavier et au doigt, la pastille de statut de la carte ouvre le même choix. Une carte annulée est
 * grisée et barrée.
 */
@Component({
  selector: 'section[app-planning-board]',
  standalone: true,
  imports: [CommonModule, PlanningToolbarComponent, IconComponent, PersonComponent, StatusChipComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div app-planning-toolbar></div>
    <div class="board">
      <section class="col" *ngFor="let col of columns" [class.over]="overStatus === col.status" [attr.aria-label]="col.status"
               (dragover)="onDragOver($event, col.status)" (dragleave)="overStatus = undefined" (drop)="onDrop($event, col.status)">
        <header class="col-head"><span class="status" [ngClass]="col.tone"><span class="status-dot" aria-hidden="true"></span>{{ col.status }}</span>
          <span class="n">{{ col.cards.length }}</span></header>
        <p class="col-empty" *ngIf="col.cards.length === 0">Aucune tâche</p>
        <article class="kcard tappable" *ngFor="let t of col.cards.slice(0, limit[col.status] || 30); trackBy: state.trackById" [attr.draggable]="tasks.canEdit(t)"
                 [class.dragging]="dragged === t" [class.cancelled]="isCancelled(t)" (dragstart)="onDragStart($event, t)" (dragend)="dragged = undefined; overStatus = undefined"
                 (click)="detail.onRowClick($event, 'task', t)" [style.--ev-soft]="t.eventTaskColor">
          <span class="ev-tag">{{ t.eventName }}</span>
          <b class="kcard-title">{{ t.description }}</b>
          <div class="kcard-foot">
            <span class="due" [class.late]="tasks.isLate(t)"><app-icon class="sm" name="clock"></app-icon>{{ t.taskDate | date:'d MMM' }}
              <ng-container *ngIf="!isClosed(t)"> · {{ rel(t.taskDate) }}</ng-container></span>
            <span (click)="$event.stopPropagation()"><app-status [task]="t"></app-status></span>
            <app-person [name]="t.responsible" [person]="t.responsiblePersonId" [compact]="true" [inactive]="state.isInactiveMember(t.responsible)"></app-person>
          </div>
        </article>
        <button type="button" class="btn more" *ngIf="col.cards.length > (limit[col.status] || 30)" (click)="limit[col.status] = (limit[col.status] || 30) + 30">
          Afficher plus ({{ col.cards.length - (limit[col.status] || 30) }})</button>
      </section>
    </div>`
})
export class PlanningBoardComponent {
  protected readonly state = inject(AppStateService);
  protected readonly tasks = inject(TasksService);
  protected readonly detail = inject(DetailService);
  private readonly today = todayIso();

  /** Nombre de cartes affichées par colonne (bouton « Afficher plus ») */
  limit: { [status: string]: number } = {};
  dragged?: PlanningTask;
  overStatus?: string;

  private source?: EventTaskGroup[];
  private cache: Column[] = [];

  /** Colonnes (tableau mis en cache tant que la liste filtrée ne change pas). */
  get columns(): Column[] {
    const groups = this.tasks.filteredEventGroups;
    if (groups !== this.source) {
      this.source = groups;
      const all = groups.flatMap((g) => g.categories.flatMap((c) => c.tasks))
        .sort((a, b) => (a.taskDate ?? '').localeCompare(b.taskDate ?? ''));
      this.cache = TASK_STATUSES
        .map((status) => ({ status, tone: taskStatusTone(status), cards: all.filter((t) => t.status === status) }));
    }
    return this.cache;
  }

  isClosed(task: PlanningTask): boolean {
    return isTaskClosed(task);
  }

  isCancelled(task: PlanningTask): boolean {
    return isTaskCancelled(task);
  }

  rel(date?: string | null): string {
    return date ? relativeDayLabel(date, this.today) : '';
  }

  onDragStart(e: DragEvent, task: PlanningTask): void {
    this.dragged = task;
    e.dataTransfer?.setData('text/plain', String(task.id));
    if (e.dataTransfer) {
      e.dataTransfer.effectAllowed = 'move';
    }
  }

  onDragOver(e: DragEvent, status: string): void {
    if (this.dragged && this.dragged.status !== status) {
      e.preventDefault();
      this.overStatus = status;
    }
  }

  onDrop(e: DragEvent, status: string): void {
    e.preventDefault();
    const task = this.dragged;
    this.dragged = undefined;
    this.overStatus = undefined;
    if (task) {
      this.tasks.setStatus(task, status);
    }
  }
}
