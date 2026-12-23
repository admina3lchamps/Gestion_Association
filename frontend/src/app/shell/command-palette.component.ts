import { AfterViewInit, Component, DestroyRef, DoCheck, ElementRef, EventEmitter, Output, ViewChild, inject, ChangeDetectionStrategy } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Observable, map } from 'rxjs';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { NavService } from '../services/nav.service';
import { TasksService } from '../services/tasks.service';
import { DetailService } from '../services/detail.service';
import { AdherentsService } from '../services/adherents.service';
import { Adherent, FavoriteKind } from '../models/planning.models';
import { ItemLinksService } from '../services/item-links.service';
import { PlanningApiService } from '../services/planning-api.service';
import { IconComponent } from '../components/icon.component';
import { normalizeForSearch, stripHtml } from '../utils/text';
import { formatDateFr } from '../utils/dates';
import { isTaskCancelled } from '../utils/task-status';

interface Entry {
  key?: string;
  group: string;
  icon: string;
  label: string;
  hint?: string;
  run: () => void;
}

interface SearchItem {
  id?: number;
  label: string;
  text: string;
  hint?: string;
}

/**
 * Recherche globale (Ctrl K) : actions, rubriques, personnes et contenus accessibles. ↑ ↓ pour choisir, Entrée pour ouvrir,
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
        <input #input type="text" [(ngModel)]="query" (ngModelChange)="active = 0" (keydown)="onKey($event)" placeholder="Rechercher dans l’application…"
               aria-label="Rechercher" role="combobox" aria-expanded="true" aria-controls="palette-list" [attr.aria-activedescendant]="results.length ? 'pal-' + active : null" />
        <button type="button" class="icon-btn overlay-close" (click)="closed.emit()" aria-label="Fermer la recherche"><app-icon class="sm" name="x"></app-icon></button></div>
      <div class="palette-list" id="palette-list" role="listbox">
        <ng-container *ngFor="let r of results; let i = index; trackBy: trackEntry">
          <div class="palette-group" *ngIf="i === 0 || results[i - 1].group !== r.group">{{ r.group }}</div>
          <button type="button" class="palette-item" role="option" [id]="'pal-' + i" [class.active]="i === active" [attr.aria-selected]="i === active"
                  (mousemove)="active = i" (click)="choose(r)">
            <app-icon class="sm" [name]="r.icon"></app-icon><span class="grow">{{ r.label }}</span><small *ngIf="r.hint">{{ r.hint }}</small></button>
        </ng-container>
      </div>
      <p class="pop-empty" role="status" *ngIf="query.trim() && (pending || failed || !results.length)">
        {{ pending ? 'Recherche en cours…' : failed ? 'Recherche incomplète : certaines rubriques sont indisponibles.' : 'Aucun résultat pour «&nbsp;' + query + '&nbsp;».' }}
      </p>
      <div class="palette-foot" aria-hidden="true"><span><span class="kbd">↑</span><span class="kbd">↓</span> choisir</span><span><span class="kbd">↵</span> ouvrir</span>
        <span><span class="kbd">Échap</span> fermer</span><span *ngIf="state.canEditSeason"><span class="kbd">Alt</span><span class="kbd">N</span> nouvelle tâche</span></div>
    </div>`
})
export class CommandPaletteComponent implements AfterViewInit, DoCheck {
  @Output() readonly closed = new EventEmitter<void>();
  @Output() readonly newTask = new EventEmitter<void>();
  @ViewChild('input') input?: ElementRef<HTMLInputElement>;
  protected readonly state = inject(AppStateService);
  private readonly nav = inject(NavService);
  private readonly tasks = inject(TasksService);
  private readonly detail = inject(DetailService);
  private readonly adherents = inject(AdherentsService);
  private readonly links = inject(ItemLinksService);
  private readonly api = inject(PlanningApiService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly items = new Map<FavoriteKind, SearchItem[]>();
  private me = this.state.me;
  private readonly seasonId = this.state.selectedSeasonId;
  private requested = false;
  pending = 0;
  failed = false;

  query = '';
  active = 0;
  private cacheKey?: string;
  private resultsChanged = false;
  private cacheAdherents?: Adherent[];
  private cache: Entry[] = [];
  private cacheDashboard = this.state.dashboard;
  private cacheMasks = this.state.hiddenNavs;
  private cacheDevice = this.state.navDevice;

  trackEntry(_index: number, entry: Entry): string {
    return entry.key ?? entry.group + ':' + entry.label + ':' + (entry.hint ?? '');
  }

  /** Une lecture par rubrique visible, à la première saisie et seulement pour la durée de la palette. */
  ngDoCheck(): void {
    this.me ??= this.state.me;
    if (this.requested || !this.query.trim() || !this.me || !this.state.settingsLoaded || this.contextChanged) return;
    this.requested = true;
    for (const { kind } of this.links.visible()) {
      const source = this.source(kind);
      if (!source) continue;
      this.pending++;
      source.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
        next: (items) => {
          this.pending--;
          this.items.set(kind, items);
          this.resultsChanged = true;
        },
        error: () => {
          this.pending--;
          this.failed = true;
        }
      });
    }
  }

  private source(kind: FavoriteKind): Observable<SearchItem[]> | undefined {
    const item = (id: number | undefined, label: string, hint: string | undefined, ...fields: (string | null | undefined)[]) =>
      ({ id, label, hint, text: normalizeForSearch([label, hint, ...fields].join(' ')) });
    switch (kind) {
      case 'stock': return this.api.getStocks().pipe(map(rows => rows.map(s =>
        item(s.id, s.name, s.category, s.subcategory, s.location, s.borrowedBy, s.notes))));
      case 'note': return this.api.getNotes().pipe(map(sections => sections.flatMap(s => s.pages.map(p =>
        item(p.id, p.title, s.name, stripHtml(p.body ?? ''))))));
      case 'todo': return this.api.getTodos().pipe(map(rows => rows.map(t =>
        item(t.id, t.title, t.eventName ?? undefined, t.responsible, t.status, ...(t.comments?.map(c => c.body) ?? [])))));
      case 'minutes': return this.api.getCrLinks(this.seasonId).pipe(map(rows => rows.map(c =>
        item(c.id, c.title, c.meetingDate ? formatDateFr(c.meetingDate) : undefined, c.createdBy))));
      case 'poll': return this.api.getPolls(this.seasonId).pipe(map(rows => rows.map(p =>
        item(p.id, p.title, undefined, p.description, ...p.options.map(o => o.label)))));
      default: return undefined; // Tâches, événements et administratif sont déjà dans le tableau de bord.
    }
  }

  ngAfterViewInit(): void {
    setTimeout(() => {
      this.input?.nativeElement.focus();
      // Les adhérents ne sont lus que par quelques écrans : sans eux, la recherche ne trouverait que ceux déjà affichés
      if (this.state.isBureau && this.nav.isVisible('bureau', 'adherents') && this.adherents.list.length === 0 && !this.adherents.adherentsLoading) {
        this.adherents.loadAdherents();
      }
    });
  }

  /** Sans saison explicitement choisie, l'API sert la saison en cours, même si le tableau de bord arrive après. */
  private get contextChanged(): boolean {
    return this.state.accountLeft || this.me !== this.state.me || this.seasonId !== this.state.selectedSeasonId;
  }

  get results(): Entry[] {
    if (this.contextChanged) return [];
    if (this.resultsChanged || this.cacheKey !== this.query || this.cacheAdherents !== this.adherents.list || this.cacheDashboard !== this.state.dashboard
        || this.cacheMasks !== this.state.hiddenNavs || this.cacheDevice !== this.state.navDevice) {
      // Une rubrique arrivée en retard peut insérer des lignes avant le choix fait au clavier.
      const selected = this.cacheKey === this.query ? this.cache[this.active] : undefined;
      this.resultsChanged = false;
      this.cacheKey = this.query;
      this.cacheAdherents = this.adherents.list;
      this.cacheDashboard = this.state.dashboard;
      this.cacheMasks = this.state.hiddenNavs;
      this.cacheDevice = this.state.navDevice;
      this.cache = this.compute();
      const key = selected && this.trackEntry(this.active, selected);
      this.active = key ? Math.max(0, this.cache.findIndex((entry, i) => this.trackEntry(i, entry) === key)) : 0;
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
    for (const t of (d?.tasks ?? []).filter((x) => match([x.description, x.eventName, x.responsible, x.category, x.status].join(' '))
        || x.comments?.some(c => match(c.body))).slice(0, 8)) {
      out.push({ key: 'task:' + t.id, group: 'Tâches', icon: 'check', label: t.description,
        hint: `${t.eventName ?? ''}${t.taskDate ? ' · ' + formatDateFr(t.taskDate) : ''}${isTaskCancelled(t) ? ' · ' + t.status : ''}`, run: () => this.detail.openTaskDetail(t) });
    }
    for (const e of (d?.events ?? []).filter((x) => match([x.name, x.globalResponsible, x.periodLabel].join(' '))).slice(0, 5)) {
      out.push({ key: 'event:' + e.id, group: 'Événements', icon: 'calendar', label: e.name, hint: formatDateFr(e.dateJ), run: () => this.detail.openEventDetail(e) });
    }
    for (const def of this.links.visible()) {
      const group = this.links.label(def);
      if (def.kind === 'admin') {
        for (const a of (d?.adminAccounts ?? []).filter(a => match([a.name, a.contactPerson, a.administrator, a.website].join(' '))).slice(0, 8)) {
          out.push({ key: 'admin:' + a.id, group, icon: def.icon, label: a.name, run: () => this.detail.openAdminDetail(a) });
        }
      }
      for (const row of (this.items.get(def.kind) ?? []).filter(item => item.text.includes(q)).slice(0, 8)) {
        const id = row.id;
        if (id != null) out.push({ key: def.kind + ':' + id, group, icon: def.icon, label: row.label, hint: row.hint,
          run: () => this.links.open(def.kind, id, def.seasonal ? this.seasonId : undefined) });
      }
    }
    const people = new Set<string>();
    for (const m of (d?.memberMatrix.rows ?? []).filter((x) => match(x.name)).slice(0, 6)) {
      people.add(m.name);
      out.push({ key: 'member:' + m.id, group: 'Personnes', icon: 'user', label: m.name, hint: 'Tâches de cette personne', run: () => {
        this.tasks.clearQuickFilters();
        this.tasks.filterResponsibles = [m.name];
        this.nav.goFiltered('planning', 'list');
      } });
    }
    if (!this.state.isBureau || !this.nav.isVisible('bureau', 'adherents')) return out;
    for (const a of this.adherents.list.filter((x) => match(this.adherents.adherentName(x)) && !people.has(this.adherents.adherentName(x))).slice(0, 5)) {
      out.push({ key: 'adherent:' + a.id, group: 'Personnes', icon: 'users', label: this.adherents.adherentName(a), hint: 'Adhérent', run: () => {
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
