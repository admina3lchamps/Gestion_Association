import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { AppStateService } from '../services/app-state.service';
import { NavService } from '../services/nav.service';
import { TasksService } from '../services/tasks.service';
import { EventsService } from '../services/events.service';
import { AdherentsService } from '../services/adherents.service';
import { MessagesService } from '../services/messages.service';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { Adherent, AssociationEvent } from '../models/planning.models';
import { relativeDayLabel, todayIso } from '../utils/dates';

/**
 * Espace bureau › Suivi : chiffres clés, points à traiter et équipe du bureau (données déjà chargées par
 * AppComponent.loadFor). Chaque point à traiter ouvre la liste concernée avec le filtre correspondant.
 */
@Component({
  selector: 'section[app-bureau-overview]',
  standalone: true,
  imports: [CommonModule, IconComponent, PersonComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div class="kpis">
      <button type="button" class="card kpi" [class.alert]="unpaid.length > 0" (click)="adherents.showList('unpaid')">
        <span class="lbl"><app-icon class="sm" name="euro"></app-icon>Cotisations en attente</span><span class="val">{{ unpaid.length }}</span>
        <span class="sub">sur {{ adherents.list.length }} adhérents</span></button>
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
          <div class="tx"><b>{{ unpaid.length }} cotisation(s) en attente</b><small>{{ unpaidNames }}</small></div>
          <button type="button" class="btn" (click)="adherents.showList('unpaid')">Voir</button></div>
        <div class="todo-item" *ngIf="tasks.unassignedCount > 0"><span class="ti tone-danger"><app-icon class="sm" name="user"></app-icon></span>
          <div class="tx"><b>{{ tasks.unassignedCount }} tâche(s) sans responsable</b><small>à attribuer dans {{ nav.pathLabel('planning', 'list') }}</small></div>
          <button type="button" class="btn" (click)="showUnassigned()">Attribuer</button></div>
        <div class="todo-item" *ngIf="tasks.inactiveCount > 0"><span class="ti tone-warning"><app-icon class="sm" name="user"></app-icon></span>
          <div class="tx"><b>{{ tasks.inactiveCount }} tâche(s) confiée(s) à un membre désactivé</b>
            <small>à réattribuer dans {{ nav.pathLabel('planning', 'list') }} ; un administrateur peut tout transférer d'un geste ({{ nav.pathLabel('admin', 'accounts') }})</small></div>
          <button type="button" class="btn" (click)="showInactive()">Voir</button></div>
        <div class="todo-item" *ngIf="tasks.lateCount > 0"><span class="ti tone-danger"><app-icon class="sm" name="alert"></app-icon></span>
          <div class="tx"><b>{{ tasks.lateCount }} tâche(s) en retard</b><small>tous responsables</small></div>
          <button type="button" class="btn" (click)="showLate()">Voir</button></div>
        <div class="todo-item" *ngIf="nextEvent as ev"><span class="ti" [style.background]="ev.taskColor" [style.color]="'#1a2233'"><app-icon class="sm" name="calendar"></app-icon></span>
          <div class="tx"><b>{{ ev.name }} · {{ rel(ev.dateJ) | lowercase }}</b><small>{{ openTasks(ev) }} tâche(s) encore ouverte(s)</small></div>
          <button type="button" class="btn" (click)="showOpenTasks(ev)">Voir</button></div>
        <div class="todo-item" *ngIf="noLead.length > 0"><span class="ti tone-danger"><app-icon class="sm" name="alert"></app-icon></span>
          <div class="tx"><b>{{ noLead.length }} événement(s) sans responsable global</b><small>{{ noLeadNames }}</small></div>
          <button type="button" class="btn" (click)="events.showWithoutLead()">Attribuer</button></div>
        <p class="muted" *ngIf="unpaid.length === 0 && tasks.unassignedCount === 0 && tasks.inactiveCount === 0 && tasks.lateCount === 0 && !nextEvent && noLead.length === 0">Rien à traiter pour le moment.</p>
      </div></section>
      <div class="stack">
        <section class="card"><div class="card-head"><h3>Équipe du bureau</h3>
          <button type="button" class="link" (click)="adherents.showList()">{{ nav.pathLabel('bureau', 'adherents') }} <app-icon class="sm" name="arrow"></app-icon></button></div>
          <div class="card-body">
            <p class="muted" *ngIf="team.length === 0">Indiquez le statut « Bureau » dans la fiche des adhérents concernés.</p>
            <div class="team" *ngFor="let m of team"><app-person [name]="adherents.adherentName(m)" [compact]="true"></app-person>
              <div class="tx"><b>{{ adherents.adherentName(m) }}</b><small>{{ m.bureauFunction || 'Bureau' }}</small></div>
              <a class="tel" *ngIf="m.phone" [href]="'tel:' + m.phone">{{ m.phone }}</a></div>
          </div></section>
      </div>
    </div>`
})
export class BureauOverviewComponent {
  protected readonly state = inject(AppStateService);
  protected readonly nav = inject(NavService);
  protected readonly tasks = inject(TasksService);
  protected readonly events = inject(EventsService);
  protected readonly adherents = inject(AdherentsService);
  protected readonly messages = inject(MessagesService);
  private readonly today = todayIso();

  private derivedFrom?: Adherent[];
  private unpaidCache: Adherent[] = [];
  private teamCache: Adherent[] = [];

  private derive(): void {
    if (this.derivedFrom !== this.adherents.list) {
      this.derivedFrom = this.adherents.list;
      this.unpaidCache = this.adherents.list.filter((a) => !a.feePaid);
      this.teamCache = this.adherents.list.filter((a) => a.role === 'BUREAU');
    }
  }

  get unpaid(): Adherent[] {
    this.derive();
    return this.unpaidCache;
  }

  get team(): Adherent[] {
    this.derive();
    return this.teamCache;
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
    return (this.state.dashboard?.tasks ?? []).filter((t) => t.eventId === ev.id && t.status !== 'Fait' && !this.tasks.isDayJ(t)).length;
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
