import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { TasksService } from '../services/tasks.service';
import { EventsService } from '../services/events.service';
import { DetailService } from '../services/detail.service';
import { AppearanceService } from '../services/appearance.service';

/**
 * Planning › Liste : activités et tâches regroupées par catégorie.
 * Posé sur <section class="panel bare" app-planning-tab> (app.component.html). Données et actions : TasksService
 * (PUT /api/tasks/{id} pour les modifications directes), EventsService (responsable global, PUT /api/events/{id}) ;
 * clic sur une tâche : fiche détaillée (DetailService).
 */
import { PlanningToolbarComponent } from './planning-toolbar.component';
import { PlanningEmptyComponent } from './planning-empty.component';
import { IconComponent } from '../components/icon.component';
import { FavoriteStarComponent } from '../components/favorite-star.component';
import { StatusChipComponent } from '../components/status-chip.component';
import { MenuOption, MenuSelectComponent, personOptions } from '../components/menu-select.component';
import { EventTaskGroup } from '../services/tasks.service';
import { relativeDayLabel, todayIso } from '../utils/dates';
import { isTaskCancelled, isTaskClosed } from '../utils/task-status';
import { PlanningTask } from '../models/planning.models';

@Component({
  selector: 'section[app-planning-tab]',
  standalone: true,
  imports: [FavoriteStarComponent, CommonModule, FormsModule, PlanningToolbarComponent, PlanningEmptyComponent, IconComponent, StatusChipComponent, MenuSelectComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './planning-tab.component.html'
})
export class PlanningTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly tasks = inject(TasksService);
  protected readonly events = inject(EventsService);
  protected readonly detail = inject(DetailService);
  protected readonly appearance = inject(AppearanceService);

  /**
   * Choix « Responsable », chacun avec l'identité de la personne du membre (mêmes tableaux tant que la liste des membres
   * ne change pas).
   */
  get responsibleOptions(): MenuOption[] {
    return personOptions(this.state.responsibleChoices);
  }

  get globalOptions(): MenuOption[] {
    return personOptions(this.state.globalResponsibleChoices);
  }

  /**
   * Tâches de l'activité comptées dans l'avancement : la tâche « Jour J », sans statut, n'en fait pas partie, ni une
   * tâche annulée (« 3/5 faites » ne la compte pas).
   */
  counted(group: EventTaskGroup): number {
    return group.categories.reduce((n, c) => n + c.tasks.filter((t) => !isTaskCancelled(t)).length, 0);
  }

  /** Tâches faites de l'activité (barre d'avancement). */
  done(group: EventTaskGroup): number {
    return group.categories.reduce((n, c) => n + c.tasks.filter((t) => t.status === 'Fait').length, 0);
  }

  isClosed(task: PlanningTask): boolean {
    return isTaskClosed(task);
  }

  isCancelled(task: PlanningTask): boolean {
    return isTaskCancelled(task);
  }

  pct(group: EventTaskGroup): number {
    const total = this.counted(group);
    return total ? Math.round((this.done(group) / total) * 100) : 0;
  }

  /** « Dans 5 j », « Demain », « En retard de 3 j »… */
  rel(date?: string | null): string {
    return date ? relativeDayLabel(date, todayIso()) : '';
  }

  /** Activité : « Passé » une fois le Jour J derrière nous. */
  relEvent(date: string): string {
    return date < todayIso() ? 'Passé' : relativeDayLabel(date, todayIso());
  }

  /** Date de l'activité : ouvre la fiche de la tâche « Jour J », sinon celle de l'activité. */
  openDayJ(group: EventTaskGroup): void {
    this.detail.openDayJ(group);
  }
}
