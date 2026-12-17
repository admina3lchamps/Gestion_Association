import { Component, Input, TemplateRef, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { AppStateService } from '../services/app-state.service';
import { TasksService } from '../services/tasks.service';
import { TodosService } from '../services/todos.service';
import { DetailService } from '../services/detail.service';
import { PlanningToolbarComponent } from './planning-toolbar.component';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { StatusChipComponent } from '../components/status-chip.component';
import { PlanningTask, TodoItem } from '../models/planning.models';
import { relativeDayLabel, todayIso } from '../utils/dates';
import { TASK_STATUSES, isTaskCancelled, isTaskClosed, taskStatusTone } from '../utils/task-status';

type Card = PlanningTask | TodoItem;

interface Column {
  status: string;
  label: string;
  tone: string;
  cards: Card[];
}

/**
 * Vue commune à « À venir » (tâches du planning) et « À faire » (actions sans saison).
 * Le sélecteur de la liste reste accessible au clavier et sur écran tactile.
 */
@Component({
  selector: 'section[app-planning-board]',
  standalone: true,
  imports: [CommonModule, PlanningToolbarComponent, IconComponent, PersonComponent, StatusChipComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div *ngIf="!todoStatus" app-planning-toolbar></div>
    <div class="board" [class.todo-board]="!!todoStatus">
      <section class="col" *ngFor="let col of columns" [class.over]="overStatus === col.status" [attr.aria-label]="col.label"
               (dragover)="onDragOver($event, col.status)" (dragleave)="overStatus = undefined" (drop)="onDrop($event, col.status)">
        <header class="col-head"><span class="status" [ngClass]="col.tone"><span class="status-dot" aria-hidden="true"></span>{{ col.label }}</span>
          <span class="n">{{ col.cards.length }}</span></header>
        <p class="col-empty" *ngIf="col.cards.length === 0">Aucune tâche</p>
        <article class="kcard tappable" *ngFor="let t of col.cards.slice(0, limit[col.status] || 30); trackBy: state.trackById" [attr.draggable]="canEdit(t)"
                 [class.dragging]="dragged === t" [class.cancelled]="isCancelled(t)" (dragstart)="onDragStart($event, t)" (dragend)="dragged = undefined; overStatus = undefined"
                 (click)="open($event, t)" [style.--ev-soft]="isTodo(t) ? t.eventColor : t.eventTaskColor">
          <span class="ev-tag" *ngIf="t.eventName">{{ t.eventName }}</span>
          <b class="kcard-title">{{ isTodo(t) ? t.title : t.description }}</b>
          <div class="kcard-foot">
            @if (isTodo(t)) {
              <span class="due" [class.late]="todos.isTodoLate(t)">{{ t.dueDate ? (t.dueDate | date:'dd/MM/yyyy') : 'Sans échéance' }}</span>
              <ng-container *ngTemplateOutlet="todoStatus; context: { $implicit: t }"></ng-container>
            } @else {
              <span class="due" [class.late]="tasks.isLate(t)"><app-icon class="sm" name="clock"></app-icon>{{ t.taskDate | date:'d MMM' }}
                <ng-container *ngIf="!isClosed(t)"> · {{ rel(t.taskDate) }}</ng-container></span>
              <span (click)="$event.stopPropagation()"><app-status [task]="t"></app-status></span>
            }
            <app-person *ngIf="t.responsible" [name]="t.responsible" [person]="t.responsiblePersonId" [compact]="true" [inactive]="state.isInactiveMember(t.responsible)"></app-person>
          </div>
        </article>
        <button type="button" class="btn more" *ngIf="col.cards.length > (limit[col.status] || 30)" (click)="limit[col.status] = (limit[col.status] || 30) + 30">
          Afficher plus ({{ col.cards.length - (limit[col.status] || 30) }})</button>
      </section>
    </div>`
})
export class PlanningBoardComponent {
  @Input() todoStatus?: TemplateRef<{ $implicit: TodoItem }>;
  protected readonly state = inject(AppStateService);
  protected readonly tasks = inject(TasksService);
  protected readonly todos = inject(TodosService);
  protected readonly detail = inject(DetailService);
  private readonly today = todayIso();

  /** Nombre de cartes affichées par colonne (bouton « Afficher plus ») */
  limit: { [status: string]: number } = {};
  dragged?: Card;
  overStatus?: string;

  private source?: Card[];
  private cache: Column[] = [];

  /** Colonnes (tableau mis en cache tant que la liste filtrée ne change pas). */
  get columns(): Column[] {
    const all = this.todoStatus ? this.todos.visibleTodos : this.tasks.boardTasks;
    if (all !== this.source) {
      this.source = all;
      const statuses = this.todoStatus ? this.todos.statuses : TASK_STATUSES;
      this.cache = statuses.map(status => ({
        status, label: this.todoStatus ? this.todos.statusLabel(status) : status,
        tone: taskStatusTone(status), cards: all.filter(t => t.status === status)
      }));
    }
    return this.cache;
  }

  isClosed(task: PlanningTask): boolean {
    return isTaskClosed(task);
  }

  isCancelled(task: Card): boolean {
    return isTaskCancelled(task);
  }

  rel(date?: string | null): string {
    return date ? relativeDayLabel(date, this.today) : '';
  }

  isTodo(card: Card): card is TodoItem {
    return 'title' in card;
  }

  canEdit(card: Card): boolean {
    return this.isTodo(card) ? this.todos.canEdit(card) : this.tasks.canEdit(card);
  }

  open(e: MouseEvent, card: Card): void {
    if (!this.isTodo(card)) this.detail.onRowClick(e, 'task', card);
    else if (!(e.target as Element)?.closest('select, button, option')) this.detail.openTodoDetail(card);
  }

  onDragStart(e: DragEvent, task: Card): void {
    if (!this.canEdit(task)) {
      e.preventDefault();
      return;
    }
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
    if (!task || !this.source?.includes(task)) return;
    if (this.isTodo(task)) this.todos.setStatus(task, status);
    else this.tasks.setStatus(task, status);
  }
}
