import { PluralPipe } from '../components/plural.pipe';
import { Component, DoCheck, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { AppStateService } from '../services/app-state.service';
import { NavService } from '../services/nav.service';
import { TasksService } from '../services/tasks.service';
import { EventsService } from '../services/events.service';
import { AdherentsService } from '../services/adherents.service';
import { MessagesService } from '../services/messages.service';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { PlanningApiService } from '../services/planning-api.service';
import { Adherent, AssociationEvent, BureauMember } from '../models/planning.models';
import { relativeDayLabel, todayIso } from '../utils/dates';
import { isTaskClosed } from '../utils/task-status';
import { bureauFunctionRank } from '../utils/bureau';
import { screenRefresh } from '../utils/screen-refresh';

/**
 * Espace bureau › Suivi : chiffres clés, points à traiter (données déjà chargées par AppComponent.loadFor) et équipe
 * du bureau — les membres du bureau de la saison affichée (GET /api/members/bureau), lus ici. Chaque point à traiter
 * ouvre la liste concernée avec le filtre correspondant.
 */
@Component({
  selector: 'section[app-bureau-overview]',
  standalone: true,
  imports: [PluralPipe, CommonModule, IconComponent, PersonComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div class="kpis">
      <button type="button" class="card kpi" [class.alert]="unpaid.length > 0" (click)="adherents.showList('unpaid')">
        <span class="lbl"><app-icon class="sm" name="euro"></app-icon>Cotisations en attente</span><span class="val">{{ unpaid.length }}</span>
        <span class="sub">sur {{ adherents.list.length | plural:'adhérent' }}</span></button>
      <button type="button" class="card kpi" (click)="showUnassigned()">
        <span class="lbl"><app-icon class="sm" name="user"></app-icon>Tâches sans responsable</span><span class="val">{{ tasks.unassignedCount }}</span>
        <span class="sub">toutes activités</span></button>
      <button type="button" class="card kpi" (click)="showEvents()">
        <span class="lbl"><app-icon class="sm" name="calendar"></app-icon>Prochain événement</span>
        <span class="val">{{ nextEvent ? (daysTo(nextEvent) === 0 ? 'Jour\u00a0J' : 'Dans ' + daysTo(nextEvent) + '\u00a0j') : '—' }}</span>
        <span class="sub">{{ nextEvent?.name || 'aucun événement à venir' }}</span></button>
      <button type="button" class="card kpi" (click)="nav.go('bureau', 'messages')">
        <span class="lbl"><app-icon class="sm" name="pin"></app-icon>Messages affichés</span><span class="val">{{ activeMessages }}</span>
        <span class="sub">à l'ouverture de l'application</span></button>
    </div>
    <div class="home-grid">
      <section class="card"><div class="card-head"><h3>À traiter</h3></div><div class="card-body">
        <div class="todo-item" *ngIf="unpaid.length > 0"><span class="ti tone-warning"><app-icon class="sm" name="euro"></app-icon></span>
          <div class="tx"><b>{{ unpaid.length | plural:'cotisation' }} en attente</b><small>{{ unpaidNames }}</small></div>
          <button type="button" class="btn" (click)="adherents.showList('unpaid')">Voir</button></div>
        <div class="todo-item" *ngIf="tasks.unassignedCount > 0"><span class="ti tone-danger"><app-icon class="sm" name="user"></app-icon></span>
          <div class="tx"><b>{{ tasks.unassignedCount | plural:'tâche' }} sans responsable</b><small>à attribuer dans {{ nav.pathLabel('planning', 'list') }}</small></div>
          <button type="button" class="btn" (click)="showUnassigned()">Attribuer</button></div>
        <div class="todo-item" *ngIf="tasks.inactiveCount > 0"><span class="ti tone-warning"><app-icon class="sm" name="user"></app-icon></span>
          <div class="tx"><b>{{ tasks.inactiveCount | plural:'tâche confiée':'tâches confiées' }} à un membre désactivé</b>
            <small>à réattribuer dans {{ nav.pathLabel('planning', 'list') }} ; un administrateur peut tout transférer d'un geste ({{ nav.pathLabel('admin', 'accounts') }})</small></div>
          <button type="button" class="btn" (click)="showInactive()">Voir</button></div>
        <div class="todo-item" *ngIf="tasks.lateCount > 0"><span class="ti tone-danger"><app-icon class="sm" name="alert"></app-icon></span>
          <div class="tx"><b>{{ tasks.lateCount | plural:'tâche' }} en retard</b><small>tous responsables</small></div>
          <button type="button" class="btn" (click)="showLate()">Voir</button></div>
        <div class="todo-item" *ngIf="nextEvent as ev"><span class="ti ev-ti" [style.--ev-soft]="ev.taskColor"><app-icon class="sm" name="calendar"></app-icon></span>
          <div class="tx"><b>{{ ev.name }} · {{ rel(ev.dateJ) | lowercase }}</b><small>{{ openTasks(ev) | plural:'tâche encore ouverte':'tâches encore ouvertes' }}</small></div>
          <button type="button" class="btn" (click)="showOpenTasks(ev)">Voir</button></div>
        <div class="todo-item" *ngIf="noLead.length > 0"><span class="ti tone-danger"><app-icon class="sm" name="alert"></app-icon></span>
          <div class="tx"><b>{{ noLead.length | plural:'événement' }} sans responsable global</b><small>{{ noLeadNames }}</small></div>
          <button type="button" class="btn" (click)="events.showWithoutLead()">Attribuer</button></div>
        <p class="muted" *ngIf="unpaid.length === 0 && tasks.unassignedCount === 0 && tasks.inactiveCount === 0 && tasks.lateCount === 0 && !nextEvent && noLead.length === 0">Rien à traiter pour le moment.</p>
      </div></section>
      <div class="stack">
        <section class="card bureau-overview-team"><div class="card-head"><h3>Équipe du bureau</h3>
          <button type="button" class="link" *ngIf="state.isAdmin" (click)="nav.go('admin', 'accounts')">{{ nav.pathLabel('admin', 'accounts') }} <app-icon class="sm" name="arrow"></app-icon></button></div>
          <div class="card-body">
            <p class="muted" *ngIf="!team && !teamFailed">Chargement…</p>
            <p class="muted" role="alert" *ngIf="!team && teamFailed">L'équipe du bureau n'a pas pu être lue.</p>
            <p class="muted" *ngIf="team && team.length === 0">Personne ne fait encore partie du bureau pour cette saison. Un administrateur
              le compose dans {{ nav.pathLabel('admin', 'accounts') }}.</p>
            <div class="team" *ngFor="let m of team; trackBy: trackMember" [attr.data-member-id]="m.id">
              <app-person [name]="m.name" [person]="m.personId" [compact]="true" [inactive]="m.inactive"></app-person>
              <div class="tx"><b>{{ m.name }}</b><small>{{ m.function || 'Membre du bureau' }}</small></div></div>
          </div></section>
      </div>
    </div>`
})
export class BureauOverviewComponent implements DoCheck {
  protected readonly state = inject(AppStateService);
  private readonly api = inject(PlanningApiService);
  protected readonly nav = inject(NavService);
  protected readonly tasks = inject(TasksService);
  protected readonly events = inject(EventsService);
  protected readonly adherents = inject(AdherentsService);
  protected readonly messages = inject(MessagesService);
  private readonly today = todayIso();

  private derivedFrom?: Adherent[];
  private unpaidCache: Adherent[] = [];

  /** Membres du bureau de la saison affichée, dans l'ordre des fonctions puis par nom ; absent tant qu'ils n'ont pas été lus */
  protected team?: BureauMember[];
  /** Saison dont l'équipe a été demandée ; seule la réponse de la dernière demande s'applique */
  private teamSeason?: number;
  private teamRequest = 0;
  /** Lecture de l'équipe en échec (elle se relit en actualisant l'écran) */
  protected teamFailed = false;

  constructor() {
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : l'équipe est relue
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => this.loadTeam());
  }

  /**
   * L'écran est créé avant la réponse de /api/me et avant le tableau de bord : l'équipe se lit dès que le rôle et la
   * saison affichée sont connus, et se relit quand la saison change.
   */
  ngDoCheck(): void {
    const season = this.seasonId;
    if (this.state.isBureau && season != null && season !== this.teamSeason) {
      this.loadTeam();
    }
  }

  private get seasonId(): number | null {
    return this.state.selectedSeasonId ?? this.state.dashboard?.season?.id ?? null;
  }

  private loadTeam(): void {
    const season = this.seasonId;
    if (!this.state.isBureau || season == null) {
      return;
    }
    if (season !== this.teamSeason) {
      this.team = undefined;
    }
    this.teamFailed = false;
    this.teamSeason = season;
    const request = ++this.teamRequest;
    this.api.getBureauTeam(season).subscribe({
      next: (list) => {
        if (request === this.teamRequest) {
          this.teamFailed = false;
          this.team = [...list].sort((a, b) => bureauFunctionRank(a.function) - bureauFunctionRank(b.function)
            || a.name.localeCompare(b.name, 'fr'));
        }
      },
      error: (e: HttpErrorResponse) => {
        if (request === this.teamRequest) {
          this.teamFailed = !this.team;
          this.state.onReadError(e);
        }
      }
    });
  }

  protected trackMember(_index: number, m: BureauMember): number {
    return m.id;
  }

  private derive(): void {
    if (this.derivedFrom !== this.adherents.list) {
      this.derivedFrom = this.adherents.list;
      this.unpaidCache = this.adherents.list.filter((a) => !a.feePaid);
    }
  }

  get unpaid(): Adherent[] {
    this.derive();
    return this.unpaidCache;
  }

  get unpaidNames(): string {
    const names = this.unpaid.slice(0, 4).map((a) => this.adherents.adherentName(a)).join(', ');
    return this.unpaid.length > 4 ? `${names}…` : names;
  }

  get nextEvent(): AssociationEvent | undefined {
    return [...(this.state.dashboard?.events ?? [])].filter((e) => e.dateJ >= this.today).sort((a, b) => a.dateJ.localeCompare(b.dateJ))[0];
  }

  get noLead(): AssociationEvent[] {
    return this.events.withoutLead;
  }

  get noLeadNames(): string {
    return this.noLead.map((e) => e.name).join(', ');
  }

  get activeMessages(): number {
    return this.messages.managed.filter((m) => m.state === 'ACTIVE').length;
  }

  daysTo(ev: AssociationEvent): number {
    return Math.round((Date.parse(ev.dateJ) - Date.parse(this.today)) / 86_400_000);
  }

  openTasks(ev: AssociationEvent): number {
    return (this.state.dashboard?.tasks ?? []).filter((t) => t.eventId === ev.id && !isTaskClosed(t) && !this.tasks.isDayJ(t)).length;
  }

  rel(date: string): string {
    return relativeDayLabel(date, this.today);
  }

  /** Chiffre clé « Prochain événement » : tous les événements. */
  showEvents(): void {
    this.events.onlyWithoutLead = false;
    this.nav.go('bureau', 'events');
  }

  /** Prochain événement : ses tâches encore ouvertes dans le Planning en liste. */
  showOpenTasks(ev: AssociationEvent): void {
    this.tasks.showOpenTasksOf(ev);
    this.nav.goFiltered('planning', 'list');
  }

  showUnassigned(): void {
    this.tasks.clearQuickFilters();
    this.tasks.onlyUnassigned = true;
    this.nav.goFiltered('planning', 'list');
  }

  showLate(): void {
    this.tasks.clearQuickFilters();
    this.tasks.onlyLate = true;
    this.nav.goFiltered('planning', 'list');
  }

  /** Tâches à faire encore confiées à un membre désactivé : la Liste, réduite à elles. */
  showInactive(): void {
    this.tasks.clearQuickFilters();
    this.tasks.onlyInactive = true;
    this.nav.goFiltered('planning', 'list');
  }
}
