import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { NavService } from './nav.service';
import { AssociationEvent, DashboardResponse } from '../models/planning.models';
import { normalizeForSearch } from '../utils/text';
import { todayIso } from '../utils/dates';
import { downloadCalendar } from '../utils/icalendar';

/**
 * Événements (activités) de la saison (injecté sous le nom `events`) : fenêtre « Nouvel événement »
 * (AddEventDialogComponent, POST /api/events avec un modèle de tâches), modifications directes dans les tableaux
 * Événements et Planning (PUT /api/events/{id}) et suppression (DELETE /api/events/{id}).
 * La duplication d'un événement se fait depuis sa fiche (DetailService.duplicateEvent).
 */
@Injectable({ providedIn: 'root' })
export class EventsService {
  constructor(
    private api: PlanningApiService,
    private state: AppStateService,
    private nav: NavService
  ) {}

  // ===== Onglet Événements : filtre « sans responsable global » =====

  /** Seuls les événements à venir sans responsable global sont affichés (lien « Attribuer » du suivi du bureau) */
  onlyWithoutLead = false;
  private visibleCache: AssociationEvent[] = [];
  private visibleSource?: DashboardResponse;
  private visibleKey = '';

  /** Événement à venir (Jour J aujourd'hui ou plus tard) dont le responsable global reste à définir. */
  isWithoutLead(ev: AssociationEvent, today = todayIso()): boolean {
    return ev.dateJ >= today && this.state.isUnassigned(ev.globalResponsible);
  }

  /** Événements à venir sans responsable global (point « à traiter » du bureau). */
  get withoutLead(): AssociationEvent[] {
    const today = todayIso();
    return (this.state.dashboard?.events ?? []).filter((e) => this.isWithoutLead(e, today));
  }

  /** Événements affichés dans l'onglet (tableau mis en cache tant que les données et le filtre ne changent pas). */
  get visibleEvents(): AssociationEvent[] {
    const dashboard = this.state.dashboard;
    const key = `${this.onlyWithoutLead}|${todayIso()}`;
    if (dashboard !== this.visibleSource || key !== this.visibleKey) {
      this.visibleSource = dashboard;
      this.visibleKey = key;
      this.visibleCache = this.onlyWithoutLead ? this.withoutLead : dashboard?.events ?? [];
    }
    return this.visibleCache;
  }

  exportCalendar(): void {
    if (!downloadCalendar('evenements', this.visibleEvents.map(e => ({ id: e.id, date: e.dateJ, summary: e.name })))) {
      this.state.showToast('Aucun événement daté à exporter.');
    }
  }

  /** Ouvre Espace bureau › Événements sur les événements à venir sans responsable global. */
  showWithoutLead(): void {
    this.onlyWithoutLead = true;
    this.nav.goFiltered('bureau', 'events');
  }

  /** Formulaire « Nouvel événement » */
  newEvent: Partial<AssociationEvent> = {
    name: '',
    dateJ: '',
    periodLabel: '',
    taskColor: '#9DC3E6',
    globalResponsible: 'À définir',
    globalResponsiblePersonId: null,
    trackAttendance: true
  };

  /** Fenêtre « Nouvel événement » ouverte */
  showAddEventModal = false;
  /** Création de l'événement en cours : bouton désactivé (pas de double envoi) */
  newEventSaving = false;
  /** Nouvel événement : modèle de tâches déduit du nom (« réunion »), modifiable. */
  newEventTemplate = 'evenement';

  /** Nom saisi : modèle « réunion » proposé si le nom contient « réunion » (accents ignorés). */
  onNewEventName(name: string): void {
    const n = normalizeForSearch(name);
    this.newEventTemplate = n.includes('reunion') ? 'reunion' : this.newEventTemplate === 'reunion' ? 'evenement' : this.newEventTemplate;
  }

  /** Fenêtre « Nouvel événement » ; Jour J proposé : début de la saison. */
  openAddEventModal(): void {
    if (this.state.dashboard) {
      this.newEvent.dateJ = this.state.dashboard.season.startDate;
    }
    this.showAddEventModal = true;
  }

  /** POST /api/events avec le modèle de tâches choisi. */
  submitNewEvent(): void {
    if (this.newEventSaving || !this.newEvent.name?.trim()) return;
    this.newEventSaving = true;
    this.api.createEvent(this.state.dashboard!.season.id, this.newEvent, this.newEventTemplate).subscribe({
      error: (e: HttpErrorResponse) => {
        this.newEventSaving = false;
        this.state.onWriteError(e);
      },
      next: () => {
        this.newEventSaving = false;
        this.showAddEventModal = false;
        this.newEvent = {
          name: '',
          dateJ: '',
          periodLabel: '',
          taskColor: '#9DC3E6',
          globalResponsible: 'À définir',
          globalResponsiblePersonId: null,
          trackAttendance: true
        };
        this.state.loadDashboard();
        this.state.showToast('Événement créé');
      }
    });
  }

  /** Modification directe dans le tableau des Événements : PUT /api/events/{id} (dates des tâches recalculées). */
  onEventChange(ev: AssociationEvent): void {
    if (!ev.id) return;
    this.api.updateEvent(ev.id, ev).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.state.loadDashboard();
        this.state.showToast(`Événement « ${ev.name} » recalculé`);
      }
    });
  }

  /**
   * Responsable global choisi dans un menu (Planning › Liste, tableau des Événements) : le nom et l'identité de la
   * personne du membre choisi — le serveur enregistre le nom de ce membre ; jamais un nom à rapprocher.
   */
  setGlobalResponsible(ev: AssociationEvent, name: string, personId: number | null | undefined): void {
    ev.globalResponsible = name;
    ev.globalResponsiblePersonId = personId ?? null;
    this.onEventChange(ev);
  }

  /** Bouton « Supprimer » du tableau des événements : confirmation, comme dans la fiche. */
  confirmRemoveEvent(ev: AssociationEvent): void {
    if (window.confirm(`Supprimer l'événement « ${ev.name} » et toutes ses tâches ?`)) {
      this.removeEvent(ev);
    }
  }

  /** DELETE /api/events/{id} (bureau ; confirmation demandée par l'appelant). */
  removeEvent(ev: AssociationEvent): void {
    if (!ev.id) return;
    this.api.deleteEvent(ev.id).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.state.loadDashboard();
        this.state.showToast('Événement supprimé');
      }
    });
  }
}
