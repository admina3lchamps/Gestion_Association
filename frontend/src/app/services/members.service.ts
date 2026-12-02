import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { MemberRow } from '../models/planning.models';

/**
 * Onglet Présences : membres et bénévoles de la saison (injecté sous le nom `members`). Les listes elles-mêmes
 * (regularMembers, volunteerMembers, presenceLevels) sont calculées par AppStateService avec les données de la saison.
 *  - fenêtre « Nouveau membre ou bénévole » (AddMemberDialogComponent, POST /api/members) ;
 *  - retrait d'un participant supplémentaire (DELETE /api/members/{id} ; un membre ne se retire plus ici : les
 *    administrateurs le désactivent, transfèrent ce dont il a la charge ou le suppriment, `shell/members-admin`) et
 *    présences (PUT /api/attendances).
 */
@Injectable({ providedIn: 'root' })
export class MembersService {
  constructor(
    private api: PlanningApiService,
    private state: AppStateService
  ) {}

  /** Formulaire « Ajouter un membre / bénévole » */
  newMemberName = '';
  newMemberCategory: 'MEMBRE' | 'BENEVOLE' = 'MEMBRE';
  /** Fenêtre « Ajouter un membre / bénévole » ouverte */
  showAddMemberModal = false;

  /** Ouvre la fenêtre « Ajouter un membre / bénévole » (formulaire vide). */
  openAddMemberModal(): void {
    this.newMemberName = '';
    this.newMemberCategory = 'MEMBRE';
    this.showAddMemberModal = true;
  }

  /** POST /api/members pour la saison affichée. */
  addMember(): void {
    const name = this.newMemberName.trim();
    if (!name) return;
    this.showAddMemberModal = false;
    this.api.createMember(this.state.dashboard!.season.id, { name, category: this.newMemberCategory }).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.newMemberName = '';
        this.state.loadDashboard();
        this.state.showToast(`« ${name} » ajouté(e)`);
      }
    });
  }

  /** Bouton « Retirer » d'un participant supplémentaire, dans le tableau des présences : confirmation, comme dans la fiche. */
  confirmRemoveMember(member: MemberRow): void {
    if (window.confirm(`Retirer « ${member.name} » et ses présences ?`)) {
      this.removeMember(member);
    }
  }

  /** DELETE /api/members/{id} (bureau, participant supplémentaire seulement ; confirmation demandée par l'appelant). */
  removeMember(member: MemberRow): void {
    if (!member.id) return;
    this.api.deleteMember(member.id).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.state.loadDashboard();
        this.state.showToast(`« ${member.name} » retiré(e)`);
      }
    });
  }

  /** Présence choisie dans le tableau : PUT /api/attendances, puis rechargement (totaux). */
  onAttendanceChange(member: MemberRow, eventId: number, status: string): void {
    if (!member.id) return;
    this.api.updateAttendance(member.id, eventId, status).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.state.loadDashboard();
      }
    });
  }
}
