import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { concatMap, Observable } from 'rxjs';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import {
  GymActivity, GymOverview, GymParticipant, GymParticipantPayload, GymPayment, GymPaymentMode, GymSession
} from '../models/planning.models';
import { todayIso } from '../utils/dates';
import { downloadCalendar } from '../utils/icalendar';
import { normalizeForSearch } from '../utils/text';

export type GymView = 'participants' | 'sessions';
export type GymParticipantFilter = 'all' | 'unpaid' | 'certificate' | 'form';

interface SessionMonth {
  label: string;
  sessions: GymSession[];
  held: number;
  cancelled: number;
}

const MONEY = new Intl.NumberFormat('fr-FR', { style: 'currency', currency: 'EUR' });
const LONG_DATE = new Intl.DateTimeFormat('fr-FR', { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' });
const MONTH = new Intl.DateTimeFormat('fr-FR', { month: 'long', year: 'numeric' });

/**
 * Onglet « Gym » (bureau et administrateurs) : participants de la section et leurs paiements, calendrier des séances,
 * pour la saison affichée. Chaque écriture renvoie l'onglet complet (GymOverview).
 */
@Injectable({ providedIn: 'root' })
export class GymService {
  readonly paymentModes: { value: GymPaymentMode; label: string; plural: string }[] = [
    { value: 'CHEQUE', label: 'Chèque', plural: 'chèques' },
    { value: 'VIREMENT', label: 'Virement', plural: 'virements' },
    { value: 'CHEQUE_VACANCES', label: 'Chèques-vacances', plural: 'chèques-vacances' },
    { value: 'ESPECES', label: 'Espèces', plural: 'espèces' },
    { value: 'AUTRE', label: 'Autre', plural: 'autres' }
  ];

  overview?: GymOverview;
  loading = false;
  saving = false;
  view: GymView = 'participants';
  selectedActivityId?: number;
  activityManagementOpen = false;
  newActivityName = '';
  activityNameDrafts: Record<number, string> = {};

  search = '';
  filter: GymParticipantFilter = 'all';

  /** Fiche d'un participant (ajout ou modification) */
  participantOpen = false;
  editingParticipantId?: number;
  participantDraft = this.emptyParticipant();
  paymentDraft = this.emptyPayment();

  /** Fenêtre d'une séance (ajout ou modification) et fenêtre des séances hebdomadaires */
  sessionOpen = false;
  editingSessionId?: number;
  sessionDraft = { sessionDate: '', label: '', cancelled: false, note: '' };
  seriesOpen = false;
  seriesDraft = { from: '', to: '', label: '' };

  /** Remarques du dernier import (montants ambigus, dates non reconnues…) */
  importWarnings: string[] = [];

  private cachedVisible: GymParticipant[] = [];
  private cachedMonths: SessionMonth[] = [];
  private dirty = true;
  private loadSequence = 0;

  constructor(
    private api: PlanningApiService,
    private state: AppStateService
  ) {
    state.seasonSelected.subscribe((season) => {
      if (state.activeTab === 'gym') {
        this.load(season.id);
      } else {
        this.overview = undefined;
      }
    });
  }

  get loaded(): boolean {
    return !!this.overview;
  }

  get canEdit(): boolean {
    return this.canManageActivities && this.selectedActivity?.active === true;
  }

  get canManageActivities(): boolean {
    return this.state.isBureau && !!this.overview?.editable && !this.loading
      && !this.state.readOnlyView && !this.state.readOnlyBlocked;
  }

  get activities(): GymActivity[] {
    return this.overview?.activities ?? [];
  }

  get selectedActivity(): GymActivity | undefined {
    const id = this.selectedActivityId ?? this.overview?.activityId;
    return this.activities.find((activity) => activity.id === id);
  }

  private get seasonId(): number | undefined {
    return this.state.selectedSeasonId ?? this.state.dashboard?.season?.id;
  }

  private get activityId(): number | undefined {
    return this.selectedActivityId ?? this.overview?.activityId;
  }

  load(seasonId = this.seasonId, activityId = this.selectedActivityId): void {
    if (!this.state.isBureau) {
      return;
    }
    const request = ++this.loadSequence;
    this.loading = true;
    this.api.getGym(seasonId, activityId).subscribe({
      next: (o) => {
        if (request !== this.loadSequence) {
          return;
        }
        this.loading = false;
        if (activityId != null && !o.activities.some((activity) => activity.id === activityId)) {
          this.selectedActivityId = undefined;
          this.clearActivityDialogs();
          this.load(seasonId, undefined);
          return;
        }
        this.apply(o);
      },
      error: (e: HttpErrorResponse) => {
        if (request !== this.loadSequence) {
          return;
        }
        this.loading = false;
        if (activityId != null && e.status === 400 && e.error?.message === 'Activité introuvable') {
          this.selectedActivityId = undefined;
          this.clearActivityDialogs();
          this.load(seasonId, undefined);
          return;
        }
        this.state.onReadError(e);
      }
    });
  }

  reloadAfterPurge(): void {
    if (!this.participantOpen || !this.overview?.editable) {
      this.closeParticipant();
      this.participantDraft = this.emptyParticipant();
    }
    this.cachedVisible = [];
    this.dirty = true;
    if (this.loaded || this.loading) {
      this.overview = undefined;
      this.load();
    }
  }

  selectActivity(id: number): void {
    if (id === this.selectedActivityId || !this.activities.some((activity) => activity.id === id)) {
      return;
    }
    this.selectedActivityId = id;
    this.clearActivityDialogs();
    this.search = '';
    this.filter = 'all';
    this.importWarnings = [];
    this.dirty = true;
    this.load(this.seasonId, id);
  }

  openActivityManagement(): void {
    if (!this.canManageActivities) {
      return;
    }
    this.activityNameDrafts = Object.fromEntries(this.activities.map((activity) => [activity.id, activity.name]));
    this.activityManagementOpen = true;
  }

  closeActivityManagement(): void {
    this.activityManagementOpen = false;
  }

  activityNameDraft(id: number): string {
    return this.activityNameDrafts[id] ?? this.activities.find((activity) => activity.id === id)?.name ?? '';
  }

  setActivityNameDraft(id: number, name: string): void {
    this.activityNameDrafts[id] = name;
  }

  createActivity(): void {
    const name = this.newActivityName.trim();
    if (!this.canManageActivities || this.saving || !name) {
      return;
    }
    this.saving = true;
    this.api.createGymActivity({ name }).subscribe({
      next: (activity) => {
        this.saving = false;
        this.newActivityName = '';
        this.applyActivity(activity);
        this.selectActivity(activity.id);
        this.state.showToast('Activité ajoutée');
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  saveActivityName(activity: GymActivity): void {
    const name = this.activityNameDraft(activity.id).trim();
    if (!this.canManageActivities || this.saving || !name || name === activity.name) {
      return;
    }
    this.runActivityUpdate(activity, { name }, 'Activité renommée');
  }

  moveActivity(activity: GymActivity, delta: -1 | 1): void {
    if (!this.canManageActivities || this.saving) {
      return;
    }
    const index = this.activities.findIndex((item) => item.id === activity.id);
    const neighbor = this.activities[index + delta];
    if (!neighbor) {
      return;
    }
    const temporaryOrder = Math.max(...this.activities.map((item) => item.displayOrder)) + 1;
    this.saving = true;
    this.api.updateGymActivity(activity.id, { displayOrder: temporaryOrder }).pipe(
      concatMap(() => this.api.updateGymActivity(neighbor.id, { displayOrder: activity.displayOrder })),
      concatMap(() => this.api.updateGymActivity(activity.id, { displayOrder: neighbor.displayOrder }))
    ).subscribe({
      next: () => {
        this.saving = false;
        this.load(this.seasonId, this.selectedActivityId);
        this.state.showToast('Ordre des activités modifié');
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.load(this.seasonId, this.selectedActivityId);
        this.state.onWriteError(e);
      }
    });
  }

  setActivityActive(activity: GymActivity, active: boolean): void {
    if (!this.canManageActivities || this.saving || activity.legacyStorage) {
      return;
    }
    if (!active && !window.confirm(`Archiver « ${activity.name} » ? Ses données seront conservées en consultation seule.`)) {
      return;
    }
    this.runActivityUpdate(activity, { active }, active ? 'Activité réactivée' : 'Activité archivée');
  }

  deleteActivity(activity: GymActivity): void {
    if (!this.canManageActivities || this.saving || activity.legacyStorage
        || !window.confirm(`Supprimer « ${activity.name} » ? Seule une activité sans données peut être supprimée.`)) {
      return;
    }
    this.saving = true;
    this.api.deleteGymActivity(activity.id).subscribe({
      next: () => {
        this.saving = false;
        if (this.selectedActivityId === activity.id) {
          this.selectedActivityId = this.activities.find((item) => item.legacyStorage)?.id;
          this.clearActivityDialogs();
        }
        this.load(this.seasonId, this.selectedActivityId);
        this.state.showToast('Activité supprimée');
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  private runActivityUpdate(activity: GymActivity, payload: { name?: string; displayOrder?: number; active?: boolean },
                            message: string): void {
    this.saving = true;
    this.api.updateGymActivity(activity.id, payload).subscribe({
      next: (updated) => {
        this.saving = false;
        this.applyActivity(updated);
        this.activityNameDrafts[updated.id] = updated.name;
        this.state.showToast(message);
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  private applyActivity(activity: GymActivity): void {
    if (!this.overview) {
      return;
    }
    const activities = this.activities.filter((item) => item.id !== activity.id);
    activities.push(activity);
    this.overview = {
      ...this.overview,
      activities: activities.sort((a, b) => a.displayOrder - b.displayOrder || a.id - b.id)
    };
  }

  private clearActivityDialogs(): void {
    this.participantOpen = false;
    this.editingParticipantId = undefined;
    this.sessionOpen = false;
    this.editingSessionId = undefined;
    this.seriesOpen = false;
  }

  // ===== Montants et dates =====

  money(value: number | null | undefined): string {
    return MONEY.format(value ?? 0);
  }

  longDate(iso: string): string {
    return LONG_DATE.format(new Date(iso + 'T12:00:00'));
  }

  modeLabel(mode: string): string {
    return this.paymentModes.find((m) => m.value === mode)?.label ?? mode;
  }

  fullName(p: { lastName: string; firstName: string }): string {
    return `${p.lastName} ${p.firstName}`.trim();
  }

  /** Reste à payer (jamais négatif ; rien pour l'animateur). */
  remaining(p: GymParticipant): number {
    return p.coach ? 0 : Math.max(0, Math.round((p.feeDue - p.totalPaid) * 100) / 100);
  }

  // ===== Participants =====

  get participants(): GymParticipant[] {
    return this.overview?.participants ?? [];
  }

  get visibleParticipants(): GymParticipant[] {
    this.recompute();
    return this.cachedVisible;
  }

  /** Inscrits (hors animateur). */
  get registeredCount(): number {
    return this.participants.filter((p) => !p.coach).length;
  }

  get totalPaid(): number {
    return this.participants.reduce((sum, p) => sum + p.totalPaid, 0);
  }

  get totalRemaining(): number {
    return this.participants.reduce((sum, p) => sum + this.remaining(p), 0);
  }

  get unpaidCount(): number {
    return this.participants.filter((p) => this.remaining(p) > 0).length;
  }

  get missingCertificateCount(): number {
    return this.participants.filter((p) => !p.medicalCertificate).length;
  }

  get missingFormCount(): number {
    return this.participants.filter((p) => !p.registrationForm).length;
  }

  setFilter(filter: GymParticipantFilter): void {
    this.filter = filter;
    this.dirty = true;
  }

  onSearchChange(value: string): void {
    this.search = value;
    this.dirty = true;
  }

  get editingParticipant(): GymParticipant | undefined {
    return this.participants.find((p) => p.id === this.editingParticipantId);
  }

  get editingIndex(): number {
    return this.editingParticipantId == null ? -1 : this.visibleParticipants.findIndex((p) => p.id === this.editingParticipantId);
  }

  openSibling(delta: -1 | 1): void {
    const next = this.visibleParticipants[this.editingIndex + delta];
    if (this.editingIndex >= 0 && next) {
      this.openParticipant(next);
    }
  }

  openParticipant(p?: GymParticipant): void {
    if (!p && !this.canEdit) {
      return;
    }
    this.editingParticipantId = p?.id;
    this.participantDraft = p
      ? {
          lastName: p.lastName, firstName: p.firstName, phone: p.phone ?? '', email: p.email ?? '', address: p.address ?? '',
          city: p.city ?? '', birthDate: p.birthDate ?? '', registrationForm: p.registrationForm,
          medicalCertificate: p.medicalCertificate, certificateDate: p.certificateDate ?? '', feeDue: p.feeDue,
          insuranceAmount: p.insuranceAmount, coach: p.coach, comment: p.comment ?? ''
        }
      : { ...this.emptyParticipant(), feeDue: this.usualFee };
    this.paymentDraft = this.emptyPayment(p);
    this.participantOpen = true;
  }

  closeParticipant(): void {
    this.participantOpen = false;
    this.editingParticipantId = undefined;
  }

  /** Cotisation la plus fréquente de la saison, proposée pour un nouveau participant. */
  private get usualFee(): number {
    const counts = new Map<number, number>();
    for (const p of this.participants) {
      if (!p.coach && p.feeDue > 0) {
        counts.set(p.feeDue, (counts.get(p.feeDue) ?? 0) + 1);
      }
    }
    let best = 0;
    let bestCount = 0;
    counts.forEach((count, fee) => {
      if (count > bestCount) {
        best = fee;
        bestCount = count;
      }
    });
    return best;
  }

  onCertificateChange(checked: boolean): void {
    this.participantDraft.medicalCertificate = checked;
    this.participantDraft.certificateDate = checked ? this.participantDraft.certificateDate || todayIso() : '';
  }

  onCoachChange(checked: boolean): void {
    this.participantDraft.coach = checked;
    if (checked) {
      this.participantDraft.feeDue = 0;
    }
  }

  saveParticipant(): void {
    const d = this.participantDraft;
    if (!this.canEdit || this.saving || !d.lastName.trim()) {
      return;
    }
    const payload: GymParticipantPayload = {
      seasonId: this.overview?.seasonId,
      lastName: d.lastName.trim(), firstName: d.firstName.trim(), phone: d.phone.trim(), email: d.email.trim(),
      address: d.address.trim(), city: d.city.trim(), birthDate: d.birthDate || null,
      registrationForm: d.registrationForm, medicalCertificate: d.medicalCertificate,
      certificateDate: d.medicalCertificate ? d.certificateDate || null : null,
      feeDue: this.amount(d.feeDue), insuranceAmount: this.amount(d.insuranceAmount), coach: d.coach, comment: d.comment.trim()
    };
    const id = this.editingParticipantId;
    this.run(id != null ? this.api.updateGymParticipant(id, payload, this.activityId)
      : this.api.createGymParticipant(payload, this.activityId),
      id != null ? 'Participant enregistré' : 'Participant ajouté', () => this.closeParticipant());
  }

  deleteParticipant(): void {
    const p = this.editingParticipant;
    if (!p || !this.canEdit || !window.confirm(`Supprimer « ${this.fullName(p)} » de la Gym, avec ses paiements ?`)) {
      return;
    }
    this.run(this.api.deleteGymParticipant(p.id, this.activityId), 'Participant supprimé', () => this.closeParticipant());
  }

  addPayment(): void {
    const p = this.editingParticipant;
    const amount = this.amount(this.paymentDraft.amount);
    if (!p || !this.canEdit || this.saving || amount <= 0) {
      return;
    }
    this.run(this.api.addGymPayment(p.id, {
      paidOn: this.paymentDraft.paidOn || null, amount, mode: this.paymentDraft.mode, note: this.paymentDraft.note.trim()
    }, this.activityId), 'Paiement enregistré', () => (this.paymentDraft = this.emptyPayment(this.editingParticipant)));
  }

  deletePayment(payment: GymPayment): void {
    if (!this.canEdit || !window.confirm(`Supprimer le paiement de ${this.money(payment.amount)} ?`)) {
      return;
    }
    this.run(this.api.deleteGymPayment(payment.id, this.activityId), 'Paiement supprimé',
      () => (this.paymentDraft = this.emptyPayment(this.editingParticipant)));
  }

  /** Lien de téléchargement du classeur Excel de la saison (participants, paiements, séances, compte). */
  get exportUrl(): string {
    return this.api.gymExportUrl(this.overview?.seasonId, this.activityId);
  }

  importFile(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = '';
    if (!file || !this.canEdit) {
      return;
    }
    if (!window.confirm(`Importer les participants depuis « ${file.name} » ?\n\nLes participants déjà présents (même nom et `
        + `prénom) sont complétés, les autres sont ajoutés. L'import peut être annulé depuis l'Historique.`)) {
      return;
    }
    this.saving = true;
    this.api.importGymFile(this.overview?.seasonId, this.activityId, file).subscribe({
      next: (r) => {
        this.saving = false;
        this.apply(r.overview);
        this.importWarnings = r.warnings ?? [];
        this.state.showToast(`Import terminé : ${r.created} ajouté(s), ${r.updated} mis à jour, ${r.payments} paiement(s)`);
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  // ===== Séances =====

  get sessions(): GymSession[] {
    return this.overview?.sessions ?? [];
  }

  get canExportCalendar(): boolean {
    return !this.loading && !!this.overview && this.overview.activityId === this.activityId
      && this.overview.seasonId === this.seasonId && this.heldSessionCount > 0;
  }

  exportCalendar(): void {
    const activity = this.selectedActivity;
    if (!activity || !this.canExportCalendar) return;
    const entries = this.sessions.filter(s => !s.cancelled).map(s => ({
      id: s.id, date: s.sessionDate, summary: s.label ? `${activity.name} — ${s.label}` : activity.name
    }));
    if (!downloadCalendar(`seances-${activity.id}`, entries)) {
      this.state.showToast('Aucune séance datée à exporter.');
    }
  }

  get heldSessionCount(): number {
    return this.sessions.filter((s) => !s.cancelled).length;
  }

  get cancelledSessionCount(): number {
    return this.sessions.length - this.heldSessionCount;
  }

  get nextSession(): GymSession | undefined {
    const today = todayIso();
    return this.sessions.find((s) => !s.cancelled && s.sessionDate >= today);
  }

  get sessionMonths(): SessionMonth[] {
    this.recompute();
    return this.cachedMonths;
  }

  isPast(s: GymSession): boolean {
    return s.sessionDate < todayIso();
  }

  openSession(s?: GymSession): void {
    if (!this.canEdit) {
      return;
    }
    this.editingSessionId = s?.id;
    this.sessionDraft = s
      ? { sessionDate: s.sessionDate, label: s.label, cancelled: s.cancelled, note: s.note ?? '' }
      : { sessionDate: '', label: this.sessions.at(-1)?.label ?? '', cancelled: false, note: '' };
    this.sessionOpen = true;
  }

  saveSession(): void {
    const d = this.sessionDraft;
    if (!this.canEdit || this.saving || !d.sessionDate) {
      return;
    }
    const payload = { sessionDate: d.sessionDate, label: d.label.trim(), cancelled: d.cancelled, note: d.note.trim() };
    const id = this.editingSessionId;
    this.run(id != null ? this.api.updateGymSession(id, payload, this.activityId)
      : this.api.createGymSession({ ...payload, seasonId: this.overview?.seasonId }, this.activityId),
      id != null ? 'Séance enregistrée' : 'Séance ajoutée', () => (this.sessionOpen = false));
  }

  toggleCancelled(s: GymSession): void {
    if (!this.canEdit) {
      return;
    }
    this.run(this.api.updateGymSession(s.id, {
      sessionDate: s.sessionDate, label: s.label, cancelled: !s.cancelled, note: s.note ?? ''
    }, this.activityId), s.cancelled ? 'Séance rétablie' : 'Séance annulée');
  }

  deleteSession(): void {
    const id = this.editingSessionId;
    if (id == null || !this.canEdit || !window.confirm('Supprimer cette séance du calendrier ?')) {
      return;
    }
    this.run(this.api.deleteGymSession(id, this.activityId), 'Séance supprimée', () => (this.sessionOpen = false));
  }

  openSeries(): void {
    if (!this.canEdit) {
      return;
    }
    this.seriesDraft = { from: '', to: '', label: this.sessions.at(-1)?.label ?? '' };
    this.seriesOpen = true;
  }

  /** Nombre de séances que la série va proposer (0 si les dates sont incomplètes ou inversées). */
  get seriesCount(): number {
    const { from, to } = this.seriesDraft;
    if (!from || !to || to < from) {
      return 0;
    }
    return Math.floor((Date.parse(to) - Date.parse(from)) / (7 * 86_400_000)) + 1;
  }

  get seriesWeekday(): string {
    return this.seriesDraft.from
      ? new Intl.DateTimeFormat('fr-FR', { weekday: 'long' }).format(new Date(this.seriesDraft.from + 'T12:00:00'))
      : '';
  }

  saveSeries(): void {
    if (!this.canEdit || this.saving || this.seriesCount === 0) {
      return;
    }
    this.run(this.api.createGymSessionSeries({
      seasonId: this.overview?.seasonId, from: this.seriesDraft.from, to: this.seriesDraft.to, label: this.seriesDraft.label.trim()
    }, this.activityId), 'Séances ajoutées', () => (this.seriesOpen = false));
  }

  // ------------------------------------------------------------------------------------------------

  private run(request: Observable<GymOverview>, toast: string, then?: () => void): void {
    this.saving = true;
    request.subscribe({
      next: (o) => {
        this.saving = false;
        this.apply(o);
        then?.();
        this.state.showToast(toast);
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  private apply(o: GymOverview): void {
    this.overview = o;
    this.selectedActivityId = o.activityId;
    this.dirty = true;
  }

  /** Montant saisi (champ numérique ou texte « 23,45 ») arrondi au centime ; 0 si vide ou incorrect. */
  private amount(value: unknown): number {
    const n = typeof value === 'number' ? value : Number(String(value ?? '').replace(/\s/g, '').replace(',', '.'));
    return Number.isFinite(n) ? Math.round(n * 100) / 100 : 0;
  }

  private recompute(): void {
    if (!this.dirty) {
      return;
    }
    this.dirty = false;
    const q = normalizeForSearch(this.search).trim();
    this.cachedVisible = this.participants.filter((p) => {
      if (this.filter === 'unpaid' && this.remaining(p) <= 0) return false;
      if (this.filter === 'certificate' && p.medicalCertificate) return false;
      if (this.filter === 'form' && p.registrationForm) return false;
      return !q || normalizeForSearch(`${p.lastName} ${p.firstName} ${p.city ?? ''} ${p.email ?? ''} ${p.phone ?? ''}`).includes(q);
    });

    const months: SessionMonth[] = [];
    for (const s of this.sessions) {
      const label = MONTH.format(new Date(s.sessionDate + 'T12:00:00'));
      let month = months.at(-1);
      if (month?.label !== label) {
        month = { label, sessions: [], held: 0, cancelled: 0 };
        months.push(month);
      }
      month.sessions.push(s);
      if (s.cancelled) {
        month.cancelled++;
      } else {
        month.held++;
      }
    }
    this.cachedMonths = months;
  }

  private emptyParticipant() {
    return {
      lastName: '', firstName: '', phone: '', email: '', address: '', city: '', birthDate: '', registrationForm: false,
      medicalCertificate: false, certificateDate: '', feeDue: 0, insuranceAmount: 0, coach: false, comment: ''
    };
  }

  /** Paiement proposé : le reste à payer du participant, à la date du jour. */
  private emptyPayment(p?: GymParticipant): { paidOn: string; amount: number; mode: GymPaymentMode; note: string } {
    return { paidOn: todayIso(), amount: p ? this.remaining(p) : 0, mode: 'CHEQUE', note: '' };
  }
}
