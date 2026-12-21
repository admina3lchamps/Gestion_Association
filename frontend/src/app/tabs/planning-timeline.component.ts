import { Component, ElementRef, NgZone, ViewChild, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { AppStateService } from '../services/app-state.service';
import { TasksService, EventTaskGroup } from '../services/tasks.service';
import { DetailService } from '../services/detail.service';
import { PlanningToolbarComponent } from './planning-toolbar.component';
import { PlanningEmptyComponent } from './planning-empty.component';
import { IconComponent } from '../components/icon.component';
import { PlanningTask } from '../models/planning.models';
import { formatDateFr, todayIso } from '../utils/dates';
import { isTaskCancelled, isTaskClosed } from '../utils/task-status';

interface Month {
  label: string;
  start: number;
  days: number;
  offset: number;
  /** Position et largeur en % des jours affichés */
  left: number;
  width: number;
}

const DAY = 86_400_000;

/**
 * Planning › Chronologie : la saison mois par mois, une ligne par activité (losange au Jour J) et, une fois dépliée, une
 * ligne par tâche. Une tâche se glisse horizontalement pour changer de date (TasksService.setDate) ; au clavier : flèches
 * gauche / droite (un jour), avec Maj (une semaine).
 */
@Component({
  selector: 'section[app-planning-timeline]',
  standalone: true,
  imports: [CommonModule, PlanningToolbarComponent, PlanningEmptyComponent, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './planning-timeline.component.html'
})
export class PlanningTimelineComponent {
  protected readonly state = inject(AppStateService);
  protected readonly tasks = inject(TasksService);
  protected readonly detail = inject(DetailService);
  private readonly zone = inject(NgZone);
  protected readonly today = todayIso();

  @ViewChild('track') track?: ElementRef<HTMLElement>;
  /** Explication affichée par le bouton « i » */
  showHelp = false;

  private totalDays = 0;
  private monthsCache: Month[] = [];
  private monthsSource?: unknown;

  /**
   * Saison élargie aux tâches et activités qui en sortent. On retire les mois passés sans travail en attente,
   * même entre deux mois utiles, sauf ceux du terminé que l'on a demandé à voir ({@link askedMonths}).
   * Une saison archivée reste consultable en entier.
   */
  get months(): Month[] {
    const d = this.state.dashboard!;
    // Les activités affichées changent avec les données comme avec les filtres : les mois les suivent
    const groups = this.tasks.filteredEventGroups;
    if (groups !== this.monthsSource) {
      this.monthsSource = groups;
      const dates = [d.season.startDate, d.season.endDate, ...d.events.map((e) => e.dateJ), ...d.tasks.map((t) => t.taskDate ?? '')]
        .filter((x) => !!x).sort();
      const open = new Set(d.tasks.filter((t) => !isTaskClosed(t) && !this.tasks.isDayJ(t))
        .map((t) => t.taskDate?.slice(0, 7)));
      const asked = this.askedMonths(groups);
      const first = new Date(Date.parse(dates[0]));
      const last = new Date(Date.parse(dates[dates.length - 1]));
      const end = Date.UTC(last.getUTCFullYear(), last.getUTCMonth() + 1, 1);
      const out: Month[] = [];
      this.totalDays = 0;
      const cursor = new Date(Date.UTC(first.getUTCFullYear(), first.getUTCMonth(), 1));
      const formatter = new Intl.DateTimeFormat('fr-FR', { month: 'short', timeZone: 'UTC' });
      while (cursor.getTime() < end) {
        const next = Date.UTC(cursor.getUTCFullYear(), cursor.getUTCMonth() + 1, 1);
        const key = cursor.toISOString().slice(0, 7);
        if (!d.season.editable || key >= this.today.slice(0, 7) || open.has(key) || asked.has(key)) {
          const label = formatter.format(cursor).replace('.', '');
          const days = (next - cursor.getTime()) / DAY;
          out.push({ label: label.charAt(0).toUpperCase() + label.slice(1), start: cursor.getTime(),
            days, offset: this.totalDays, left: 0, width: 0 });
          this.totalDays += days;
        }
        cursor.setTime(next);
      }
      for (const month of out) {
        month.left = month.offset / this.totalDays * 100;
        month.width = month.days / this.totalDays * 100;
      }
      this.monthsCache = out;
    }
    return this.monthsCache;
  }

  /**
   * Mois du terminé que l'on a demandé à voir : tâches et Jour J des événements terminés affichés (puce « Terminés »,
   * événement choisi dans le filtre « Événement »), tâches faites ou annulées retenues par le filtre « Statut ».
   */
  private askedMonths(groups: EventTaskGroup[]): Set<string | undefined> {
    const byStatus = this.tasks.filterStatuses.length > 0;
    const asked = new Set<string | undefined>();
    for (const group of groups) {
      const done = this.tasks.isEventDone(group.event);
      if (done) {
        // Un événement peut ne pas avoir de date (« Date à définir ») : rien à ajouter pour son Jour J
        asked.add(this.tasks.dayJDate(group)?.slice(0, 7));
      }
      if (done || byStatus) {
        for (const t of this.tasksOf(group)) {
          if (isTaskClosed(t)) {
            asked.add(t.taskDate?.slice(0, 7));
          }
        }
      }
    }
    return asked;
  }

  private tasksOf(group: EventTaskGroup): PlanningTask[] {
    return group.categories.flatMap((c) => c.tasks);
  }

  private monthAt(ms: number): Month | undefined {
    return this.months.find((m) => ms >= m.start && ms < m.start + m.days * DAY);
  }

  pos(iso?: string | null): number {
    if (!iso) return 0;
    const ms = Date.parse(iso);
    const month = this.monthAt(ms);
    return month ? (month.offset + (ms - month.start) / DAY + 0.5) / this.totalDays * 100
      : ms < this.months[0].start ? 0 : 100;
  }

  /** Date qui tombe dans les mois affichés (les mois passés sans rien à faire sont masqués). */
  inRange(iso?: string | null): boolean {
    return !!iso && !!this.monthAt(Date.parse(iso));
  }

  get todayVisible(): boolean {
    return this.inRange(this.today);
  }

  /** Tâches d'une activité, hors « Jour J » (déjà représenté par le losange). */
  rows(group: EventTaskGroup): PlanningTask[] {
    return this.tasksOf(group).filter((t) => !t.taskDate || this.inRange(t.taskDate));
  }

  isClosed(task: PlanningTask): boolean {
    return isTaskClosed(task);
  }

  isCancelled(task: PlanningTask): boolean {
    return isTaskCancelled(task);
  }

  tip(task: PlanningTask): string {
    return `${task.description} · ${task.taskDate ? formatDateFr(task.taskDate) : ''} · ${task.status}`;
  }

  // ===== Glissement d'une tâche (souris, doigt, stylet) =====

  /** Appui prolongé (ms) qui « saisit » une tâche au doigt ; déplacement (px) qui la saisit à la souris */
  private static readonly HOLD_MS = 450;
  private static readonly MOUSE_START_PX = 8;

  /**
   * Tâche touchée : `active` devient vrai quand elle est réellement saisie (appui prolongé au doigt, déplacement net à la
   * souris). Avant cela, un geste au doigt reste un défilement ou un changement d'onglet : la date ne bouge pas.
   */
  drag?: { task: PlanningTask; startX: number; startY: number; days: number; active: boolean; touch: boolean; timer?: ReturnType<typeof setTimeout> };

  dragDate(task: PlanningTask): string | undefined {
    return this.drag?.task === task && this.drag.active ? this.shift(task.taskDate as string, this.drag.days) : task.taskDate;
  }

  private shift(iso: string, days: number): string {
    return new Date(Date.parse(iso) + days * DAY).toISOString().slice(0, 10);
  }

  onPointerDown(e: PointerEvent, task: PlanningTask): void {
    if (e.button > 0) {
      return;
    }
    const touch = e.pointerType !== 'mouse';
    const el = e.currentTarget as HTMLElement;
    const drag: NonNullable<PlanningTimelineComponent['drag']> = { task, startX: e.clientX, startY: e.clientY, days: 0, active: false, touch };
    this.drag = drag;
    if (!this.tasks.canEdit(task) || !task.taskDate) {
      return;
    }
    if (touch) {
      // Au doigt : la tâche n'est saisie qu'après un appui maintenu sans bouger
      drag.timer = setTimeout(() => {
        if (this.drag === drag) {
          this.zone.run(() => (drag.active = true));
          el.setPointerCapture?.(e.pointerId);
          navigator.vibrate?.(15);
        }
      }, PlanningTimelineComponent.HOLD_MS);
    } else {
      el.setPointerCapture(e.pointerId);
    }
  }

  onPointerMove(e: PointerEvent): void {
    const drag = this.drag;
    const width = this.track?.nativeElement.clientWidth;
    if (!drag || !width) {
      return;
    }
    const dx = e.clientX - drag.startX;
    if (!drag.active) {
      const far = Math.hypot(dx, e.clientY - drag.startY) > PlanningTimelineComponent.MOUSE_START_PX;
      if (drag.touch) {
        // Le doigt a bougé avant la fin de l'appui : c'est un défilement, la tâche n'est pas saisie
        if (far) {
          this.cancelDrag();
        }
        return;
      }
      if (!far || !this.tasks.canEdit(drag.task) || !drag.task.taskDate) {
        return;
      }
      drag.active = true;
    }
    // Le déplacement suit l'axe comprimé, mais l'enregistrement attend des jours calendaires.
    const from = Date.parse(drag.task.taskDate!);
    const month = this.monthAt(from);
    if (!month) return;
    const index = month.offset + (from - month.start) / DAY + Math.round(dx / width * this.totalDays);
    const target = this.months.find((m) => index < m.offset + m.days) ?? this.months[this.months.length - 1];
    const days = (target.start - from) / DAY + index - target.offset;
    if (days !== drag.days) {
      this.zone.run(() => (drag.days = days));
    }
  }

  /** Tâche saisie au doigt : la page et la chronologie ne défilent pas pendant le déplacement. */
  onTouchMove(e: TouchEvent): void {
    if (this.drag?.active && e.cancelable) {
      e.preventDefault();
    }
  }

  cancelDrag(): void {
    clearTimeout(this.drag?.timer);
    this.drag = undefined;
  }

  onPointerUp(task: PlanningTask): void {
    const drag = this.drag;
    this.cancelDrag();
    if (!drag || drag.task !== task) {
      return;
    }
    if (!drag.active) {
      this.detail.openTaskDetail(task);
      return;
    }
    if (drag.days === 0) {
      return;
    }
    const from = task.taskDate as string;
    const to = this.shift(from, drag.days);
    const past = from < this.today ? '\n\nAttention : cette tâche est déjà passée.' : '';
    // Laisse l'affichage revenir à la date d'origine avant la question
    setTimeout(() => {
      if (window.confirm(`Déplacer « ${task.description} » du ${formatDateFr(from)} au ${formatDateFr(to)} ?${past}`)) {
        this.tasks.setDate(task, to, true);
      }
    });
  }

  onKey(e: KeyboardEvent, task: PlanningTask): void {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      this.detail.openTaskDetail(task);
    } else if ((e.key === 'ArrowLeft' || e.key === 'ArrowRight') && this.tasks.canEdit(task) && task.taskDate) {
      e.preventDefault();
      this.tasks.setDate(task, this.shift(task.taskDate, (e.key === 'ArrowLeft' ? -1 : 1) * (e.shiftKey ? 7 : 1)));
    }
  }
}
