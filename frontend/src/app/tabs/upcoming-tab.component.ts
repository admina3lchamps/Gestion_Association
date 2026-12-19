import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { PersonComponent } from '../components/person.component';
import { IconComponent } from '../components/icon.component';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { EventTaskGroup, TasksService } from '../services/tasks.service';
import { MyTasksService } from '../services/my-tasks.service';
import { DetailService } from '../services/detail.service';
import { TaskFiltersComponent } from './task-filters.component';
import { OnlyMineComponent } from './only-mine.component';
import { MenuOption, MenuSelectComponent, personOptions } from '../components/menu-select.component';
import { DashboardResponse, PlanningTask } from '../models/planning.models';
import { todayIso } from '../utils/dates';

/**
 * Ligne de la liste d'« À venir » : une tâche, ou le repère du Jour J d'une activité (`dayJ` : activité et sa tâche
 * « Jour J », ouverts par DetailService.openDayJ). `date` : date de la ligne ; `key` : identité stable (trackBy).
 */
export interface UpcomingRow {
  key: string;
  date: string;
  task?: PlanningTask;
  dayJ?: EventTaskGroup;
}

/**
 * Onglet « À venir » : tâches non faites par date, en retard d'abord (mêmes filtres que le Planning, sans « Fait »).
 * Posé sur <section class="panel" app-upcoming-tab>. Données : TasksService.upcomingTasks ; clic : fiche détaillée.
 * Entre les tâches, une ligne « ★ Jour J » par activité dont le Jour J est aujourd'hui ou plus tard (voir `rows`).
 */
@Component({
  selector: 'section[app-upcoming-tab]',
  standalone: true,
  imports: [PersonComponent, CommonModule, FormsModule, IconComponent, TaskFiltersComponent, OnlyMineComponent, MenuSelectComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './upcoming-tab.component.html'
})
export class UpcomingTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly tasks = inject(TasksService);
  protected readonly detail = inject(DetailService);
  private readonly myTasks = inject(MyTasksService);

  constructor() {
    // Retour en liste, volontaire ou après masquage : ne pas garder de filtre propre au tableau sans commande pour le retirer.
    this.tasks.filterStatuses = this.tasks.upcomingFilterStatuses;
    this.tasks.onlyLate = this.tasks.onlyUnassigned = this.tasks.onlyInactive = this.tasks.showDoneEvents = false;
  }

  /**
   * Choix « Responsable » du tableau, chacun avec l'identité de la personne du membre : même menu que dans Planning ›
   * Liste (mêmes tableaux tant que la liste des membres ne change pas).
   */
  get responsibleOptions(): MenuOption[] {
    return personOptions(this.state.responsibleChoices);
  }

  private rowsCache: UpcomingRow[] = [];
  private rowsTasks?: PlanningTask[];
  private rowsDashboard?: DashboardResponse;
  private rowsKey = '';

  /**
   * Tâches d'« À venir » et, à leur place chronologique, le repère du Jour J de chaque activité à venir (date de
   * TasksService.dayJDate, aujourd'hui compris). Le repère n'est pas une tâche : il n'est pas compté et les flèches de
   * la fiche ne le parcourent pas. Il suit le filtre « Événement » et la recherche (sur le nom de l'activité), mais
   * pas les filtres « Responsable », « Statut » ni « Mes tâches » : c'est un repère dans le temps. Il précède les
   * tâches du même jour (il annonce la journée) ; absent si la tâche « Jour J » de l'activité est déjà dans la liste
   * (non faite). Tableau gardé tant que les tâches, les données, ces filtres et la date du jour ne changent pas.
   */
  get rows(): UpcomingRow[] {
    const dashboard = this.state.dashboard;
    const tasks = this.tasks.upcomingTasks;
    const today = todayIso();
    const query = this.tasks.searchQuery.trim().toLowerCase();
    const picked = this.tasks.filterEventIds;
    const key = [picked.join(','), query, today].join('|');
    if (this.rowsTasks === tasks && this.rowsDashboard === dashboard && this.rowsKey === key) {
      return this.rowsCache;
    }
    this.rowsTasks = tasks;
    this.rowsDashboard = dashboard;
    this.rowsKey = key;
    const listed = new Set(tasks.filter((t) => this.tasks.isDayJ(t)).map((t) => t.eventId));
    const markers: UpcomingRow[] = (dashboard?.events ?? [])
      .filter((ev) => ev.id !== undefined && !listed.has(ev.id)
        && (picked.length === 0 || picked.includes(ev.id))
        && (!query || ev.name.toLowerCase().includes(query)))
      .map((ev) => {
        const group: EventTaskGroup = {
          event: ev, tasks: [], categories: [],
          dayJ: dashboard!.tasks.filter((t) => t.eventId === ev.id && this.tasks.isDayJ(t))
        };
        return { key: 'j' + ev.id, date: this.tasks.dayJDate(group), dayJ: group };
      })
      .filter((r) => !!r.date && r.date >= today)
      .sort((a, b) => a.date.localeCompare(b.date) || a.dayJ!.event.name.localeCompare(b.dayJ!.event.name, 'fr'));
    const rows: UpcomingRow[] = [];
    let next = 0;
    for (const task of tasks) {
      const date = task.taskDate ?? '';
      while (next < markers.length && markers[next].date <= date) {
        rows.push(markers[next++]);
      }
      rows.push({ key: 't' + task.id, date, task });
    }
    rows.push(...markers.slice(next));
    this.rowsCache = rows;
    return rows;
  }

  /** trackBy de la liste : une tâche par son identifiant, un repère par son activité. */
  trackRow(_index: number, row: UpcomingRow): string {
    return row.key;
  }

  /** Fin du message de la liste vide : ce qui la vide (case « Mes tâches », filtres de la barre). */
  get emptyFor(): string {
    if (this.myTasks.onlyMine && this.myTasks.myMemberName) {
      return this.tasks.hasActiveFilters ? ' pour vous avec ces filtres' : ' pour vous';
    }
    return this.tasks.hasActiveFilters ? ' pour ces filtres' : '';
  }
}
