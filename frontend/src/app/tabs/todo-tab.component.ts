import { IconComponent } from '../components/icon.component';
import { TileReorderDirective } from '../components/tile-reorder.directive';
import { PersonComponent } from '../components/person.component';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { TodosService } from '../services/todos.service';
import { DetailService } from '../services/detail.service';
import { OnlyMineComponent } from './only-mine.component';
import { TodoItem } from '../models/planning.models';
import { FavoriteStarComponent } from '../components/favorite-star.component';
import { taskStatusTone } from '../utils/task-status';
import { NavService } from '../services/nav.service';
import { PlanningBoardComponent } from './planning-board.component';

/**
 * Onglet « À faire » : liste des choses à faire de l'association (TodosService, GET /api/todos à l'ouverture de l'onglet).
 * Posé sur <section class="panel" app-todo-tab>. Statut : PUT /api/todos/{id} ; clic : fiche détaillée.
 */
@Component({
  selector: 'section[app-todo-tab]',
  standalone: true,
  imports: [IconComponent, PersonComponent, FavoriteStarComponent, CommonModule, FormsModule, OnlyMineComponent, TileReorderDirective, PlanningBoardComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './todo-tab.component.html'
})
export class TodoTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly nav = inject(NavService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly todos = inject(TodosService);
  protected readonly detail = inject(DetailService);
  protected readonly statusTone = taskStatusTone;

  changeStatus(t: TodoItem, select: HTMLSelectElement): void {
    const status = select.value;
    // En cas de refus le modèle ne change pas : Angular ne remettrait pas la liste à sa place.
    select.value = t.status;
    this.todos.setStatus(t, status);
  }

  /** Clic sur une ligne « À faire » : ouvre la fiche, sauf sur un champ, un bouton ou un lien. */
  onTodoRowClick(e: MouseEvent, t: TodoItem): void {
    if (!(e.target as HTMLElement | null)?.closest('input, select, textarea, button, a, label')) {
      this.detail.openTodoDetail(t);
    }
  }
}
