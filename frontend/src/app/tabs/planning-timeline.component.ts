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
  /** Position et largeur en % de la saison */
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

  private startMs = 0;
  private endMs = 1;
  private monthsCache: Month[] = [];
  private monthsSource?: unknown;

  /**
   * Mois affichés (tableau mis en cache) : la saison, élargie aux mois des tâches et activités qui en sortent
   * (ex. préparation en juillet pour une activité de septembre).
   */
  get months(): Month[] {
    const d = this.state.dashboard!;
    if (d !== this.monthsSource) {
      this.monthsSource = d;
      const dates = [d.season.startDate, d.season.endDate, ...d.events.map((e) => e.dateJ), ...d.tasks.map((t) => t.taskDate ?? '')]
        .filter((x) => !!x).sort();
      const first = new Date(Date.parse(dates[0]));
      const last = new Date(Date.parse(dates[dates.length - 1]));
      this.startMs = Date.UTC(first.getUTCFullYear(), first.getUTCMonth(), 1);
      this.endMs = Date.UTC(last.getUTCFullYear(), last.getUTCMonth() + 1, 1);
      const out: Month[] = [];
      const total = this.endMs - this.startMs;
      const cursor = new Date(this.startMs);
      while (cursor.getTime() < this.endMs) {
        const next = Date.UTC(cursor.getUTCFullYear(), cursor.getUTCMonth() + 1, 1);
        const label = new Intl.DateTimeFormat('fr-FR', { month: 'short', timeZone: 'UTC' }).format(cursor).replace('.', '');
        out.push({ label: label.charAt(0).toUpperCase() + label.slice(1), left: ((cursor.getTime() - this.startMs) / total) * 100,
          width: ((next - cursor.getTime()) / total) * 100 });
        cursor.setTime(next);
      }
      this.monthsCache = out;
    }
    return this.monthsCache;
  }

  /** Position d'une date en % de la saison (bornée à la saison). */
  pos(iso?: string | null): number {
    if (!iso) {
      return 0;
    }
    const p = ((Date.parse(iso) + DAY / 2 - this.startMs) / (this.endMs - this.startMs)) * 100;
    return Math.max(0, Math.min(100, p));
  }

  get todayVisible(): boolean {
    const t = Date.parse(this.today);
    return t >= this.startMs && t < this.endMs;
  }

  /** Tâches d'une activité, hors « Jour J » (déjà représenté par le losange). */
  rows(group: EventTaskGroup): PlanningTask[] {
    return group.categories.flatMap((c) => c.tasks);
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
    const days = Math.round((dx / width) * ((this.endMs - this.startMs) / DAY));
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
