import { AfterViewInit, Component, ElementRef, EventEmitter, Output, ViewChild, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { NavService } from '../services/nav.service';
import { TasksService } from '../services/tasks.service';
import { DetailService } from '../services/detail.service';
import { AdherentsService } from '../services/adherents.service';
import { Adherent } from '../models/planning.models';
import { IconComponent } from '../components/icon.component';
import { normalizeForSearch } from '../utils/text';
import { formatDateFr } from '../utils/dates';
import { isTaskCancelled } from '../utils/task-status';

interface Entry {
  group: string;
  icon: string;
  label: string;
  hint?: string;
  run: () => void;
}

/**
 * Recherche globale (Ctrl K) : actions, rubriques, tâches, événements et personnes. ↑ ↓ pour choisir, Entrée pour ouvrir,
 * Échap pour fermer ; Alt N : nouvelle tâche. Posé sur <div class="palette-wrap" app-command-palette>.
 */
@Component({
  selector: 'div[app-command-palette]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div class="palette" role="dialog" aria-modal="true" aria-label="Recherche" (click)="$event.stopPropagation()">
      <div class="palette-input"><app-icon name="search"></app-icon>
        <input #input type="text" [(ngModel)]="query" (ngModelChange)="active = 0" (keydown)="onKey($event)" placeholder="Rechercher une tâche, un membre, une rubrique…"
               aria-label="Rechercher" role="combobox" aria-expanded="true" aria-controls="palette-list" [attr.aria-activedescendant]="'pal-' + active" />
        <button type="button" class="icon-btn overlay-close" (click)="closed.emit()" aria-label="Fermer la recherche"><app-icon class="sm" name="x"></app-icon></button></div>
      <div class="palette-list" id="palette-list" role="listbox">
        <p class="pop-empty" *ngIf="results.length === 0">Aucun résultat pour « {{ query }} ».</p>
        <ng-container *ngFor="let r of results; let i = index">
          <div class="palette-group" *ngIf="i === 0 || results[i - 1].group !== r.group">{{ r.group }}</div>
          <button type="button" class="palette-item" role="option" [id]="'pal-' + i" [class.active]="i === active" [attr.aria-selected]="i === active"
                  (mousemove)="active = i" (click)="choose(r)">
            <app-icon class="sm" [name]="r.icon"></app-icon><span class="grow">{{ r.label }}</span><small *ngIf="r.hint">{{ r.hint }}</small></button>
        </ng-container>
      </div>
      <div class="palette-foot" aria-hidden="true"><span><span class="kbd">↑</span><span class="kbd">↓</span> choisir</span><span><span class="kbd">↵</span> ouvrir</span>
        <span><span class="kbd">Échap</span> fermer</span><span *ngIf="state.canEditSeason"><span class="kbd">Alt</span><span class="kbd">N</span> nouvelle tâche</span></div>
    </div>`
})
export class CommandPaletteComponent implements AfterViewInit {
  @Output() readonly closed = new EventEmitter<void>();
  @Output() readonly newTask = new EventEmitter<void>();
  @ViewChild('input') input?: ElementRef<HTMLInputElement>;
  protected readonly state = inject(AppStateService);
  private readonly nav = inject(NavService);
  private readonly tasks = inject(TasksService);
  private readonly detail = inject(DetailService);
  private readonly adherents = inject(AdherentsService);

  query = '';
  active = 0;
  private cacheKey?: string;
  private cacheAdherents?: Adherent[];
  private cache: Entry[] = [];

  ngAfterViewInit(): void {
    setTimeout(() => {
      this.input?.nativeElement.focus();
      // Les adhérents ne sont lus que par quelques écrans : sans eux, la recherche ne trouverait que ceux déjà affichés
      if (this.state.isBureau && this.nav.isVisible('bureau', 'adherents') && this.adherents.list.length === 0 && !this.adherents.adherentsLoading) {
        this.adherents.loadAdherents();
      }
    });
  }

  /** Résultats (tableau mis en cache tant que la recherche et la liste des adhérents ne changent pas). */
  get results(): Entry[] {
    if (this.cacheKey !== this.query || this.cacheAdherents !== this.adherents.list) {
      this.cacheKey = this.query;
      this.cacheAdherents = this.adherents.list;
      this.cache = this.compute();
    }
    return this.cache;
  }

  private compute(): Entry[] {
    const q = normalizeForSearch(this.query.trim());
    const match = (text?: string | null) => !q || normalizeForSearch(text).includes(q);
    const out: Entry[] = [];
    if (this.state.canEditSeason && match('nouvelle tâche')) {
      out.push({ group: 'Actions', icon: 'plus', label: 'Nouvelle tâche', hint: 'Alt N', run: () => this.newTask.emit() });
    }
    const pages = [...this.nav.mainPages, ...this.nav.staffPages];
    for (const p of pages) {
      const subs = this.nav.visibleSubs(p.id);
      if (subs.length === 0 && match(p.label)) {
        out.push({ group: 'Rubriques', icon: p.icon, label: p.label, run: () => this.nav.go(p.id) });
      }
      for (const s of subs.filter((x) => match(`${p.label} ${x.label}`))) {
        out.push({ group: 'Rubriques', icon: s.icon, label: s.label, hint: p.label, run: () => this.nav.go(s.page, s.id) });
      }
    }
    const settings = this.nav.labelOf('settings');
    if (match(settings)) {
      out.push({ group: 'Rubriques', icon: 'sliders', label: settings, run: () => this.nav.go('settings') });
    }
    if (!q) {
      return out;
    }
    const d = this.state.dashboard;
    for (const t of (d?.tasks ?? []).filter((x) => match(`${x.description} ${x.eventName} ${x.responsible}`)).slice(0, 8)) {
      out.push({ group: 'Tâches', icon: 'check', label: t.description,
        hint: `${t.eventName ?? ''}${t.taskDate ? ' · ' + formatDateFr(t.taskDate) : ''}${isTaskCancelled(t) ? ' · ' + t.status : ''}`, run: () => this.detail.openTaskDetail(t) });
    }
    for (const e of (d?.events ?? []).filter((x) => match(x.name)).slice(0, 5)) {
      out.push({ group: 'Événements', icon: 'calendar', label: e.name, hint: formatDateFr(e.dateJ), run: () => this.detail.openEventDetail(e) });
    }
    const people = new Set<string>();
    for (const m of (d?.memberMatrix.rows ?? []).filter((x) => match(x.name)).slice(0, 6)) {
      people.add(m.name);
      out.push({ group: 'Personnes', icon: 'user', label: m.name, hint: 'Tâches de cette personne', run: () => {
        this.tasks.clearQuickFilters();
        this.tasks.filterResponsibles = [m.name];
        this.nav.goFiltered('planning', 'list');
      } });
    }
    for (const a of this.adherents.list.filter((x) => match(this.adherents.adherentName(x)) && !people.has(this.adherents.adherentName(x))).slice(0, 5)) {
      out.push({ group: 'Personnes', icon: 'users', label: this.adherents.adherentName(a), hint: 'Adhérent', run: () => {
        this.nav.go('bureau', 'adherents');
        this.adherents.openAdherent(a);
      } });
    }
    return out;
  }

  choose(entry: Entry): void {
    this.closed.emit();
    entry.run();
  }

  onKey(e: KeyboardEvent): void {
    const n = this.results.length;
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      this.active = n ? (this.active + (e.key === 'ArrowDown' ? 1 : n - 1)) % n : 0;
      setTimeout(() => document.getElementById(`pal-${this.active}`)?.scrollIntoView({ block: 'nearest' }));
    } else if (e.key === 'Enter' && this.results[this.active]) {
      e.preventDefault();
      this.choose(this.results[this.active]);
    } else if (e.altKey && e.key.toLowerCase() === 'n' && this.state.canEditSeason) {
      e.preventDefault();
      this.closed.emit();
      this.newTask.emit();
    }
  }
}
