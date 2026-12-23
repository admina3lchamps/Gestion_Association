import { IconComponent } from '../components/icon.component';
import { CommonModule } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, DestroyRef, DoCheck, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { Observable } from 'rxjs';
import { PersonComponent } from '../components/person.component';
import { FestivalEdition, FestivalParticipant, FestivalReferenceKind } from '../models/planning.models';
import { AppStateService } from '../services/app-state.service';
import { PlanningApiService } from '../services/planning-api.service';
import { UndoService } from '../services/undo.service';
import { screenRefresh } from '../utils/screen-refresh';

type PersonDraft = Omit<FestivalParticipant, 'id'>;

/**
 * Fête patronale › Participants : inscrits de l'édition de la saison affichée (membres ou personnes externes), avec
 * leur association et leur rôle choisis dans deux listes gérées par le bureau (fenêtres « Associations… » et
 * « Rôles… » : ajout, renommage répercuté sur les participants des saisons modifiables, suppression d'un choix
 * inutilisé — copie de la fenêtre « Lieux… » des Stocks). Une valeur portée qui n'est plus dans la liste reste proposée
 * (option de secours). Chargé à la demande (`@defer`). Posé sur <section class="panel" app-festival-tab>.
 */
@Component({
  selector: 'section[app-festival-tab]',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.Eager,
  imports: [IconComponent, CommonModule, FormsModule, PersonComponent],
  templateUrl: './festival-tab.component.html'
})
export class FestivalTabComponent implements DoCheck {
  readonly state = inject(AppStateService);
  private readonly api = inject(PlanningApiService);
  private readonly destroy = inject(DestroyRef);

  edition?: FestivalEdition;
  loading = false;
  failed = false;
  loaded = false;
  saving = false;
  editing = false;
  id?: number;
  person: PersonDraft = this.emptyPerson();

  /** Choix proposés : associations et rôles (listes communes à toutes les éditions) */
  references: Record<FestivalReferenceKind, string[]> = { organizations: [], roles: [] };
  /** Fenêtre « Associations… » ou « Rôles… » ouverte (bureau) */
  referenceDialog: FestivalReferenceKind | null = null;
  referenceDraft = '';
  referenceSaving = false;
  readonly referenceTitles: Record<FestivalReferenceKind, string> = { organizations: 'Associations', roles: 'Rôles' };
  private referenceRequests: Record<FestivalReferenceKind, number> = { organizations: 0, roles: 0 };

  private key?: string;
  private request = 0;
  private visit = 0;

  constructor() {
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => this.reload());
    inject(UndoService).undone.pipe(takeUntilDestroyed()).subscribe(() => this.reload());
  }

  /** Inscriptions : bureau, saison modifiable. */
  get canEdit(): boolean {
    return this.state.isBureau && !this.state.readOnlyBlocked && !this.state.readOnlyView
      && this.loaded && this.edition?.editable === true;
  }

  /** Listes d'associations et de rôles : bureau, quelle que soit la saison (elles servent à toutes les éditions). */
  get canManageLists(): boolean {
    return this.state.isBureau && !this.state.readOnlyBlocked && !this.state.readOnlyView && this.loaded;
  }

  get existingMemberUnavailable(): boolean {
    return this.person.memberId != null && !this.edition?.members.some((member) => member.id === this.person.memberId);
  }

  private get seasonId(): number | undefined {
    return this.state.selectedSeasonId ?? this.state.season?.id;
  }

  ngDoCheck(): void {
    const user = this.state.me;
    const accessible = user && (this.state.festivalEnabled || this.state.isAdmin) && !this.state.accountLeft
      && this.seasonId != null;
    const key = accessible ? JSON.stringify([user.username, this.state.isBureau, this.state.isAdmin, user.viewAsUser,
      this.seasonId]) : undefined;
    if (key === this.key) return;
    this.key = key;
    this.visit++;
    this.request++;
    this.loading = this.loaded = this.failed = this.saving = false;
    this.edition = undefined;
    this.referenceDialog = null;
    this.cancel();
    this.reload();
  }

  reload(): void {
    if (!this.key || this.saving) return;
    const season = this.seasonId;
    if (season == null) return;
    const request = ++this.request;
    this.loading = true;
    this.failed = false;
    this.api.festivalParticipants(season).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: (edition) => {
        if (request !== this.request) return;
        this.edition = edition;
        this.loaded = true;
        this.loading = false;
      },
      error: (e: HttpErrorResponse) => {
        if (request !== this.request) return;
        this.loading = false;
        this.failed = true;
        this.state.onReadError(e);
      }
    });
    this.loadReferences('organizations');
    this.loadReferences('roles');
  }

  /** Associations ou rôles ; seule la réponse de la dernière demande s'applique. */
  private loadReferences(kind: FestivalReferenceKind): void {
    const request = ++this.referenceRequests[kind];
    this.api.getFestivalReferences(kind).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: (names) => {
        if (request === this.referenceRequests[kind]) this.references[kind] = names ?? [];
      },
      error: (e: HttpErrorResponse) => {
        if (request === this.referenceRequests[kind]) this.state.onReadError(e);
      }
    });
  }

  openPerson(entry?: FestivalParticipant): void {
    this.id = entry?.id;
    this.editing = true;
    this.person = entry ? { memberId: entry.memberId, name: entry.name, organization: entry.organization ?? '', role: entry.role ?? '' }
      : this.emptyPerson();
  }

  cancel(): void {
    this.editing = false;
    this.id = undefined;
    this.person = this.emptyPerson();
  }

  save(): void {
    const season = this.edition?.seasonId;
    if (!this.canEdit || this.saving || season == null) return;
    this.write(this.api.saveFestivalParticipant(season, this.person, this.id));
  }

  remove(id: number, name: string): void {
    const season = this.edition?.seasonId;
    if (!this.canEdit || this.saving || season == null || !window.confirm(`Retirer « ${name} » des participants ?`)) return;
    this.write(this.api.deleteFestivalParticipant(id, season), 'Participant retiré');
  }

  // ===== Fenêtres « Associations… » et « Rôles… » (bureau) =====

  openReferences(kind: FestivalReferenceKind): void {
    if (!this.canManageLists) return;
    this.referenceDraft = '';
    this.referenceDialog = kind;
    this.loadReferences(kind);
  }

  /**
   * Ajout (sans `input`) ou renommage (à la sortie du champ de la ligne) ; un renommage est répercuté par le serveur
   * sur les participants des saisons modifiables : la liste des participants est relue. Refus : l'ancien nom revient.
   */
  changeReference(kind: FestivalReferenceKind, name: string, input?: HTMLInputElement): void {
    const to = (input?.value ?? this.referenceDraft).trim();
    if (!this.canManageLists || this.referenceSaving || !to || to === name) {
      if (input) input.value = name;
      return;
    }
    this.referenceSaving = true;
    this.api.saveFestivalReference(kind, to, input ? name : undefined).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: (names) => {
        this.referenceSaving = false;
        this.referenceRequests[kind]++;
        this.references[kind] = names ?? [];
        if (!input) {
          this.referenceDraft = '';
          return;
        }
        const field = kind === 'organizations' ? 'organization' : 'role';
        if (this.person[field] === name) this.person[field] = to;
        this.reload();
      },
      error: (e: HttpErrorResponse) => {
        this.referenceSaving = false;
        if (input) input.value = name;
        this.state.onWriteError(e);
      }
    });
  }

  /** Suppression d'un choix, après confirmation ; refusée par le serveur tant qu'un participant le porte. */
  removeReference(kind: FestivalReferenceKind, name: string): void {
    if (!this.canManageLists || this.referenceSaving || !window.confirm(`Supprimer « ${name} » de la liste ?`)) return;
    this.referenceSaving = true;
    this.api.deleteFestivalReference(kind, name).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: () => {
        this.referenceSaving = false;
        this.references[kind] = this.references[kind].filter((value) => value !== name);
        this.loadReferences(kind);
      },
      error: (e: HttpErrorResponse) => {
        this.referenceSaving = false;
        this.state.onWriteError(e);
      }
    });
  }

  readonly trackById = (_index: number, item: { id: number }): number => item.id;

  /**
   * Personne d'un participant qui est un membre (pastille : image du compte relié à cette personne), retrouvée par
   * l'identifiant du membre parmi ceux de la saison affichée — jamais par le nom. Personne externe ou membre d'une
   * autre saison : null (initiales).
   */
  personOf(entry: FestivalParticipant): number | null {
    if (entry.memberId == null || this.state.dashboard?.season?.id !== this.edition?.seasonId) return null;
    return this.state.dashboard?.memberMatrix.rows.find((r) => r.id === entry.memberId)?.personId ?? null;
  }
  readonly trackByName = (_index: number, name: string): string => name;

  private write(source: Observable<unknown>, message = 'Enregistré'): void {
    const visit = this.visit;
    this.saving = true;
    source.pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: () => {
        if (visit !== this.visit) return;
        this.saving = false;
        this.cancel();
        this.state.showToast(message);
        this.reload();
      },
      error: (e: HttpErrorResponse) => {
        if (visit !== this.visit) return;
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  private emptyPerson(): PersonDraft {
    return { memberId: null, name: '', organization: '', role: '' };
  }
}
