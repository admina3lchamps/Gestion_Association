import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Observable } from 'rxjs';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import {
  GymOverview, GymParticipant, GymParticipantPayload, GymPayment, GymPaymentMode, GymSession
} from '../models/planning.models';
import { todayIso } from '../utils/dates';
import { normalizeForSearch } from '../utils/text';

export type GymView = 'participants' | 'sessions';
export type GymParticipantFilter = 'all' | 'unpaid' | 'certificate' | 'form';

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
  private cachedMonths: { label: string; sessions: GymSession[] }[] = [];
  private dirty = true;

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
    return this.state.isBureau && !!this.overview?.editable && !this.state.readOnlyView && !this.state.readOnlyBlocked;
  }

  private get seasonId(): number | undefined {
    return this.state.selectedSeasonId ?? this.state.dashboard?.season?.id;
  }

  load(seasonId = this.seasonId): void {
    if (!this.state.isBureau) {
      return;
    }
    this.loading = true;
    this.api.getGym(seasonId).subscribe({
      next: (o) => {
        this.loading = false;
        this.apply(o);
      },
      error: (e: HttpErrorResponse) => {
        this.loading = false;
        this.state.onWriteError(e);
      }
    });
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
    this.run(id != null ? this.api.updateGymParticipant(id, payload) : this.api.createGymParticipant(payload),
      id != null ? 'Participant enregistré' : 'Participant ajouté', () => this.closeParticipant());
  }

  deleteParticipant(): void {
    const p = this.editingParticipant;
    if (!p || !this.canEdit || !window.confirm(`Supprimer « ${this.fullName(p)} » de la Gym, avec ses paiements ?`)) {
      return;
    }
    this.run(this.api.deleteGymParticipant(p.id), 'Participant supprimé', () => this.closeParticipant());
  }

  addPayment(): void {
    const p = this.editingParticipant;
    const amount = this.amount(this.paymentDraft.amount);
    if (!p || !this.canEdit || this.saving || amount <= 0) {
      return;
    }
    this.run(this.api.addGymPayment(p.id, {
      paidOn: this.paymentDraft.paidOn || null, amount, mode: this.paymentDraft.mode, note: this.paymentDraft.note.trim()
    }), 'Paiement enregistré', () => (this.paymentDraft = this.emptyPayment(this.editingParticipant)));
  }

  deletePayment(payment: GymPayment): void {
    if (!this.canEdit || !window.confirm(`Supprimer le paiement de ${this.money(payment.amount)} ?`)) {
      return;
    }
    this.run(this.api.deleteGymPayment(payment.id), 'Paiement supprimé',
      () => (this.paymentDraft = this.emptyPayment(this.editingParticipant)));
  }

  /** Lien de téléchargement du classeur Excel de la saison (participants, paiements, séances, compte). */
  get exportUrl(): string {
    return this.api.gymExportUrl(this.overview?.seasonId);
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
    this.api.importGymFile(this.overview?.seasonId, file).subscribe({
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

  get sessionMonths(): { label: string; sessions: GymSession[] }[] {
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
    this.run(id != null ? this.api.updateGymSession(id, payload)
      : this.api.createGymSession({ ...payload, seasonId: this.overview?.seasonId }),
      id != null ? 'Séance enregistrée' : 'Séance ajoutée', () => (this.sessionOpen = false));
  }

  toggleCancelled(s: GymSession): void {
    if (!this.canEdit) {
      return;
    }
    this.run(this.api.updateGymSession(s.id, {
      sessionDate: s.sessionDate, label: s.label, cancelled: !s.cancelled, note: s.note ?? ''
    }), s.cancelled ? 'Séance rétablie' : 'Séance annulée');
  }

  deleteSession(): void {
    const id = this.editingSessionId;
    if (id == null || !this.canEdit || !window.confirm('Supprimer cette séance du calendrier ?')) {
      return;
    }
    this.run(this.api.deleteGymSession(id), 'Séance supprimée', () => (this.sessionOpen = false));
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
    }), 'Séances ajoutées', () => (this.seriesOpen = false));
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

    const months: { label: string; sessions: GymSession[] }[] = [];
    for (const s of this.sessions) {
      const label = MONTH.format(new Date(s.sessionDate + 'T12:00:00'));
      const last = months.at(-1);
      if (last?.label === label) {
        last.sessions.push(s);
      } else {
        months.push({ label, sessions: [s] });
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
