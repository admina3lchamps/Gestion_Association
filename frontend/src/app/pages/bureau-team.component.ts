import { Component, DoCheck, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Observable } from 'rxjs';
import { AccountingEditor, AdminMember, AdminMembers, BureauLegacy } from '../models/planning.models';
import { PlanningApiService } from '../services/planning-api.service';
import { AppStateService } from '../services/app-state.service';
import { NavService } from '../services/nav.service';
import { AppearanceService } from '../services/appearance.service';
import { UndoService } from '../services/undo.service';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { screenRefresh } from '../utils/screen-refresh';
import { BUREAU_FUNCTIONS, bureauFunctionRank } from '../utils/bureau';

/** Membre du bureau affiché, avec les comptes reliés que la comptabilité connaît (composés une fois par lecture). */
interface TeamLine {
  member: AdminMember;
  /** Comptes reliés à ce membre (`AccountingEditor.memberId`) : le droit de modifier la comptabilité se règle sur eux */
  accounts: AccountingEditor[];
}

/**
 * Administration › Bureau : composition du bureau de la saison affichée — les membres de cette saison
 * (GET /api/admin/members?seasonId=) qui en font partie, avec leur fonction. Ajout (un membre actif de la saison),
 * changement de fonction, retrait : PUT /api/admin/members/{id}/bureau (administrateurs, saison modifiable) — la même
 * donnée que le poste réglé dans Comptes › Membres. Droit de modifier la comptabilité : réglé sur le compte relié au
 * membre par un administrateur (`AccountingEditor.memberId`) — jamais deviné d'après un nom ; un membre sans compte
 * relié renvoie vers Comptes ; un droit resté à un compte relié à aucun membre du bureau est signalé, révocable.
 * Rappel des anciennes fonctions des fiches adhérents (lecture seule, masquable). Affichage pour le bureau :
 * Espace bureau › Suivi.
 * Smartphone : un bloc par membre — pastille, nom et corbeille sur une ligne, fonction puis droit comptable dessous.
 */
@Component({
  selector: 'section[app-bureau-team]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, PersonComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <section class="card set-card bureau-team">
      <div class="card-head"><h3>Composition du bureau</h3><span class="muted head-note">saison {{ seasonLabel || state.seasonLabel }}</span></div>
      <div class="hint-box"><app-icon class="sm" name="briefcase"></app-icon><span>Le bureau se compose parmi les membres de la saison,
        avec leur image de profil ; le poste de chacun se règle aussi dans {{ nav.pathLabel('admin', 'accounts') }} (carte « Membres »). Il est
        visible du bureau ({{ nav.pathLabel('bureau', 'overview') }}) et recopié dans la saison suivante. Le poste ne donne pas, à lui seul, de
        droits dans l'application : ils viennent des groupes Microsoft 365. Le droit de modifier la comptabilité se règle ci-dessous, pour
        le compte relié à chaque membre.</span></div>
      <div class="hint-box warn" *ngIf="state.isAdmin && !canEdit"><app-icon class="sm" name="lock"></app-icon><span>Saison en consultation
        seule : la composition du bureau ne peut plus y être modifiée.</span></div>
      <div class="card-body">
        <div class="skeleton" style="height: 48px" *ngIf="!members && !membersFailed"></div>
        <p class="hint warn bureau-team-failed" role="alert" *ngIf="membersFailed">Les membres de la saison n'ont pas pu être lus.
          <button type="button" class="btn btn-outline btn-sm" (click)="loadAll()">Réessayer</button></p>
        <p class="muted" *ngIf="editorsLoading">Chargement des comptes autorisés…</p>
        <p class="hint warn" *ngIf="editorsError">La liste des comptes n'a pas pu être actualisée ; leurs droits affichés peuvent être périmés.</p>
        <p class="muted" *ngIf="members && team.length === 0">Personne ne fait encore partie du bureau pour cette saison.</p>
        <!-- Ordinateur : les lignes partagent les colonnes de cette liste (redesign.css, « Administration › Bureau ») -->
        <div class="team-list">
          <div class="team team-edit" *ngFor="let t of team; trackBy: trackLine" [attr.data-member-id]="t.member.id">
            <app-person [name]="t.member.name" [person]="t.member.personId" [compact]="true" [inactive]="t.member.inactive"></app-person>
            <b class="team-name">{{ t.member.name }}<span class="person-off" *ngIf="t.member.inactive"> (désactivé)</span></b>
            <!-- Smartphone : corbeille au bout de la ligne du nom, fonction dessous sur toute la largeur.
                 Ordinateur : nom, fonction, corbeille sur une ligne. L'ordre du modèle suit l'ordre affiché (tabulation). -->
            <ng-container *ngIf="canEdit && appearance.isMobile" [ngTemplateOutlet]="removeButton" [ngTemplateOutletContext]="{ $implicit: t.member }"></ng-container>
            <input #fn type="text" class="input team-function" [value]="t.member.bureauFunction || ''" maxlength="100" list="bureau-functions"
                   [disabled]="!canEdit || saving" placeholder="Fonction (ex. Président·e)" [attr.aria-label]="'Fonction de ' + t.member.name"
                   (change)="setFunction(t.member, fn)" (keydown.enter)="fn.blur()" />
            <ng-container *ngIf="canEdit && !appearance.isMobile" [ngTemplateOutlet]="removeButton" [ngTemplateOutletContext]="{ $implicit: t.member }"></ng-container>
            <div class="team-accounting" *ngFor="let a of t.accounts; trackBy: trackEditor" [attr.data-username]="a.username">
              <label>
                <input type="checkbox" class="switch accounting-switch" [checked]="a.editor"
                       [disabled]="saving || editorsLoading || editorsError || !canEdit"
                       [attr.aria-label]="'Autoriser ' + a.displayName + ' (compte de ' + t.member.name + ') à modifier la comptabilité'"
                       (change)="setEditor(a, $any($event.target).checked, $any($event.target))" />
                <span>Modifier la comptabilité<ng-container *ngIf="t.accounts.length > 1 || a.displayName !== t.member.name"> — {{ a.displayName }}</ng-container></span>
              </label>
            </div>
            <div class="team-accounting needs-match" *ngIf="editorsReady && t.accounts.length === 0">
              <span class="team-accounting-hint">Aucun compte relié à ce membre : le droit de modifier la comptabilité ne peut pas lui être
                ouvert. Reliez son compte dans {{ nav.pathLabel('admin', 'accounts') }} (« Gérer les comptes… »).</span>
            </div>
          </div>

          <div class="team-add" *ngIf="canEdit && members">
            <select class="input team-add-member" [(ngModel)]="newId" aria-label="Membre à ajouter au bureau">
              <option [ngValue]="null">Ajouter un membre…</option>
              <option *ngFor="let m of candidates; trackBy: trackMember" [ngValue]="m.id">{{ m.name }}</option>
            </select>
            <input type="text" class="input team-add-function" [(ngModel)]="newFunction" maxlength="100" list="bureau-functions"
                   placeholder="Fonction" aria-label="Fonction au bureau" (keydown.enter)="add()" />
            <button type="button" class="btn primary team-add-btn" [disabled]="newId === null || saving" (click)="add()"><app-icon class="sm" name="plus"></app-icon>Ajouter</button>
          </div>
        </div>
        <ng-template #removeButton let-m>
          <button type="button" class="icon-btn team-remove" [disabled]="saving" (click)="remove(m)" [attr.aria-label]="'Retirer ' + m.name + ' du bureau'"
                  title="Retirer du bureau"><app-icon class="sm" name="trash"></app-icon></button>
        </ng-template>
        <div class="accounting-orphans" *ngIf="orphanEditors.length">
          <h4>Droit comptable d'un compte relié à aucun membre du bureau</h4>
          <p class="hint">Ce droit ne peut plus être ouvert à ces comptes, mais il n'est pas retiré automatiquement. Décochez un compte pour
            le lui retirer, ou reliez-le au membre du bureau dans {{ nav.pathLabel('admin', 'accounts') }}.</p>
          <label class="accounting-orphan" *ngFor="let e of orphanEditors; trackBy: trackEditor" [attr.data-username]="e.username">
            <input type="checkbox" class="switch accounting-switch" [checked]="e.editor"
                   [disabled]="saving || editorsLoading || editorsError || state.readOnlyView"
                   [attr.aria-label]="'Droit de modifier la comptabilité pour ' + e.displayName + ', relié à aucun membre du bureau'"
                   (change)="setEditor(e, $any($event.target).checked, $any($event.target))" />
            <span>{{ e.displayName }} — {{ e.memberName ? 'relié à ' + e.memberName + ', qui n\\'est pas au bureau cette saison' : 'relié à aucun membre' }}</span>
          </label>
        </div>
        <p class="hint" *ngIf="canEdit">La personne n'est pas dans la liste ? Les membres s'ajoutent dans {{ nav.pathLabel('people', 'presences') }} ;
          un membre désactivé se réactive dans {{ nav.pathLabel('admin', 'accounts') }}.</p>
        <datalist id="bureau-functions"><option *ngFor="let f of functions" [value]="f"></option></datalist>

        <div class="bureau-legacy" *ngIf="legacy && !legacy.dismissed && legacy.members.length > 0">
          <h4>Rappel : anciennes fonctions des fiches adhérents</h4>
          <p class="hint">Le bureau se notait auparavant sur les fiches adhérents ({{ nav.pathLabel('bureau', 'adherents') }}). Voici, pour
            mémoire, ce qui y était noté pour cette saison : rien n'en est repris automatiquement, composez le bureau ci-dessus.</p>
          <ul class="bureau-legacy-list">
            <li *ngFor="let l of legacy.members; trackBy: trackLegacy">{{ l.name }}<span class="muted"> — {{ l.function || 'sans fonction' }}</span></li>
          </ul>
          <button type="button" class="btn btn-outline btn-sm bureau-legacy-dismiss" *ngIf="state.isAdmin && !state.readOnlyView" [disabled]="saving"
                  (click)="setLegacyDismissed(true)">Masquer ce rappel</button>
        </div>
        <!-- Rappel masqué (pour toutes les saisons) : il se rétablit d'ici, ces fonctions n'étant visibles nulle part ailleurs -->
        <p class="hint bureau-legacy-restore" *ngIf="legacy?.dismissed && state.isAdmin && !state.readOnlyView">
          <button type="button" class="link bureau-legacy-show" [disabled]="saving" (click)="setLegacyDismissed(false)">Afficher de nouveau le
            rappel des anciennes fonctions</button></p>
      </div>
    </section>`
})
export class BureauTeamComponent implements DoCheck {
  protected readonly state = inject(AppStateService);
  protected readonly nav = inject(NavService);
  protected readonly appearance = inject(AppearanceService);
  private readonly api = inject(PlanningApiService);
  private readonly undo = inject(UndoService);
  protected readonly functions = BUREAU_FUNCTIONS;

  newId: number | null = null;
  newFunction = '';
  saving = false;

  /** Membres de la saison affichée ; absent tant qu'ils n'ont pas été lus */
  protected members?: AdminMember[];
  protected membersFailed = false;
  protected seasonLabel = '';
  /** Saison dont les données ont été demandées ; seule la réponse de la dernière demande s'applique */
  private loadedSeason?: number;
  private membersRequest = 0;

  editors: AccountingEditor[] = [];
  editorsLoading = false;
  editorsError = false;
  private editorsRequest = 0;

  /** Rappel des anciennes fonctions (absent tant qu'il n'a pas été lu) */
  protected legacy?: BureauLegacy;
  private legacyRequest = 0;

  private teamSource?: AdminMember[];
  private teamEditors?: AccountingEditor[];
  private teamCache: TeamLine[] = [];
  private candidatesCache: AdminMember[] = [];
  private orphanCache: AccountingEditor[] = [];

  constructor() {
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : tout est relu, hors d'un enregistrement en cours
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => {
      if (!this.saving) {
        this.loadAll();
      }
    });
    // Action annulée par la flèche « Annuler » : la composition affichée n'est peut-être plus celle du serveur
    this.undo.undone.pipe(takeUntilDestroyed()).subscribe(() => this.loadAll());
  }

  /**
   * L'écran est créé avant la réponse de /api/me et avant le tableau de bord : tout se lit dès que le rôle et la saison
   * affichée sont connus, et se relit quand la saison change.
   */
  ngDoCheck(): void {
    const season = this.seasonId;
    if (this.state.isAdmin && season != null && season !== this.loadedSeason) {
      this.loadAll();
    }
  }

  /** Saison affichée : la composition en dépend. */
  private get seasonId(): number | null {
    return this.state.selectedSeasonId ?? this.state.dashboard?.season?.id ?? null;
  }

  /** Composition modifiable : administrateur, saison en cours ou à venir (hors « Vue comme » et lecture seule). */
  get canEdit(): boolean {
    return this.state.isAdmin && this.state.canEditSeason;
  }

  /** Comptes lus : le message « aucun compte relié » peut être dit. */
  protected get editorsReady(): boolean {
    return this.state.isAdmin && !this.editorsLoading && !this.editorsError && this.editorsRequest > 0;
  }

  protected loadAll(): void {
    const season = this.seasonId;
    if (!this.state.isAdmin || season == null) {
      return;
    }
    if (season !== this.loadedSeason) {
      this.members = undefined;
      this.legacy = undefined;
      this.editors = [];
      this.newId = null;
    }
    this.loadedSeason = season;
    this.loadMembers(season);
    this.loadEditors(season);
    this.loadLegacy(season);
  }

  private loadMembers(season: number): void {
    this.membersFailed = false;
    const request = ++this.membersRequest;
    this.api.getAdminMembers(season).subscribe({
      next: (list) => {
        if (request === this.membersRequest) {
          this.applyMembers(list);
        }
      },
      error: (e: HttpErrorResponse) => {
        if (request === this.membersRequest) {
          this.membersFailed = !this.members;
          this.state.onReadError(e);
        }
      }
    });
  }

  private applyMembers(list: AdminMembers): void {
    this.members = list.members;
    this.seasonLabel = list.seasonLabel;
    this.membersFailed = false;
    if (this.newId !== null && !this.candidates.some((m) => m.id === this.newId)) {
      this.newId = null;
    }
  }

  private loadEditors(season: number): void {
    this.editorsLoading = true;
    this.editorsError = false;
    const request = ++this.editorsRequest;
    this.api.accountingEditors(season).subscribe({
      next: (list) => {
        if (request !== this.editorsRequest) {
          return;
        }
        this.editors = list;
        this.editorsLoading = false;
        this.editorsError = false;
      },
      error: (e: HttpErrorResponse) => {
        if (request !== this.editorsRequest) {
          return;
        }
        this.editorsLoading = false;
        this.editorsError = true;
        this.state.onReadError(e);
      }
    });
  }

  private loadLegacy(season: number): void {
    const request = ++this.legacyRequest;
    this.api.getBureauLegacy(season).subscribe({
      next: (legacy) => {
        if (request === this.legacyRequest) {
          this.legacy = legacy;
        }
      },
      // Simple rappel : une lecture en échec ne l'affiche pas, sans autre message
      error: () => undefined
    });
  }

  trackLine = (_: number, t: TeamLine): number => t.member.id;
  trackMember = (_: number, m: AdminMember): number => m.id;
  trackEditor = (_: number, e: AccountingEditor): string => e.username;
  trackLegacy = (_: number, l: { adherentId: number }): number => l.adherentId;

  /** Membres du bureau, dans l'ordre des fonctions proposées puis par nom, avec leurs comptes (tableau mis en cache). */
  get team(): TeamLine[] {
    this.refresh();
    return this.teamCache;
  }

  /** Membres actifs de la saison qui ne font pas partie du bureau, par nom. */
  get candidates(): AdminMember[] {
    this.refresh();
    return this.candidatesCache;
  }

  /** Comptes qui gardent le droit de modifier la comptabilité sans être reliés à un membre du bureau de la saison. */
  get orphanEditors(): AccountingEditor[] {
    this.refresh();
    return this.orphanCache;
  }

  private refresh(): void {
    if (this.teamSource === this.members && this.teamEditors === this.editors) {
      return;
    }
    this.teamSource = this.members;
    this.teamEditors = this.editors;
    const members = this.members ?? [];
    const byName = (a: AdminMember, b: AdminMember) => a.name.localeCompare(b.name, 'fr');
    // Les lignes déjà affichées sont gardées (même objet) tant que leur membre et ses comptes n'ont pas changé
    const previous = new Map(this.teamCache.map((t) => [t.member.id, t]));
    this.teamCache = members.filter((m) => m.bureau)
      .sort((a, b) => bureauFunctionRank(a.bureauFunction) - bureauFunctionRank(b.bureauFunction) || byName(a, b))
      .map((member) => {
        const accounts = this.editors.filter((e) => e.memberId === member.id);
        const old = previous.get(member.id);
        return old && old.member === member && sameAccounts(old.accounts, accounts) ? old : { member, accounts };
      });
    this.candidatesCache = members.filter((m) => !m.bureau && !m.inactive).sort(byName);
    const team = new Set(this.teamCache.map((t) => t.member.id));
    this.orphanCache = this.editors.filter((e) => e.editor && (e.memberId == null || !team.has(e.memberId)));
  }

  setEditor(e: AccountingEditor, editor: boolean, box: HTMLInputElement): void {
    // Ouvrir le droit : saison modifiable ; le retirer reste toujours possible (hors « Vue comme une personne »)
    if (this.saving || this.editorsLoading || this.editorsError || this.state.readOnlyView || (editor && !this.canEdit)) {
      box.checked = e.editor;
      return;
    }
    this.saving = true;
    const request = ++this.editorsRequest;
    this.api.setAccountingEditor(e.username, editor, this.loadedSeason).subscribe({
      next: (list) => {
        this.saving = false;
        if (request === this.editorsRequest) {
          this.editors = list;
        }
        this.state.showToast(editor ? `${e.displayName} peut modifier la comptabilité` : `${e.displayName} ne fait plus que consulter la comptabilité`);
      },
      error: (err: HttpErrorResponse) => {
        this.saving = false;
        box.checked = e.editor;
        this.state.onWriteError(err);
        if (this.loadedSeason != null) {
          this.loadEditors(this.loadedSeason);
        }
      }
    });
  }

  add(): void {
    const member = this.candidates.find((m) => m.id === this.newId);
    if (member) {
      const fn = this.newFunction.trim() || null;
      this.save(this.api.setMemberBureau(member.id, true, fn), `« ${member.name} » entre au bureau${fn ? ` (${fn})` : ''}`, () => {
        this.newId = null;
        this.newFunction = '';
      });
    }
  }

  setFunction(m: AdminMember, input: HTMLInputElement): void {
    const value = input.value.trim();
    if (value === (m.bureauFunction ?? '')) {
      input.value = value;
      return;
    }
    this.save(this.api.setMemberBureau(m.id, true, value || null),
      value ? `Fonction de « ${m.name} » : ${value}` : `« ${m.name} » n'a plus de fonction au bureau`,
      undefined, () => (input.value = m.bureauFunction ?? ''));
  }

  remove(m: AdminMember): void {
    if (window.confirm(`Retirer « ${m.name} » du bureau ?\n\nIl reste membre de la saison ; sa fonction au bureau est effacée.`)) {
      this.save(this.api.setMemberBureau(m.id, false, null), `« ${m.name} » ne fait plus partie du bureau`);
    }
  }

  /**
   * « Masquer ce rappel » / « Afficher de nouveau le rappel… » : réglage commun à toutes les saisons
   * (PUT /api/admin/members/bureau-legacy) ; la réponse est le rappel de la saison chargée.
   */
  setLegacyDismissed(dismissed: boolean): void {
    if (this.saving || !this.state.isAdmin || this.state.readOnlyView) {
      return;
    }
    this.saving = true;
    const request = ++this.legacyRequest;
    this.api.setBureauLegacyDismissed(dismissed, this.loadedSeason).subscribe({
      next: (legacy) => {
        this.saving = false;
        if (request === this.legacyRequest) {
          this.legacy = legacy;
        }
        this.state.showToast(dismissed ? 'Rappel des anciennes fonctions masqué' : 'Rappel des anciennes fonctions affiché de nouveau');
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  /**
   * Enregistre un changement de poste ; la réponse est la liste des membres à jour. Les comptes sont relus : le droit
   * comptable suit le poste (un membre qui sort du bureau ne peut plus le recevoir). Refus : message du serveur, la
   * liste est relue.
   */
  private save(call: Observable<AdminMembers>, message: string, done?: () => void, failed?: () => void): void {
    if (!this.canEdit || this.saving) {
      failed?.();
      return;
    }
    this.saving = true;
    const request = ++this.membersRequest;
    call.subscribe({
      next: (list) => {
        this.saving = false;
        if (request === this.membersRequest) {
          this.applyMembers(list);
        }
        if (this.loadedSeason != null) {
          this.loadEditors(this.loadedSeason);
        }
        this.state.showToast(message);
        done?.();
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        failed?.();
        this.state.onWriteError(e);
        if (this.loadedSeason != null) {
          this.loadMembers(this.loadedSeason);
        }
      }
    });
  }
}

function sameAccounts(a: AccountingEditor[], b: AccountingEditor[]): boolean {
  return a.length === b.length && a.every((e, i) => e === b[i]);
}
