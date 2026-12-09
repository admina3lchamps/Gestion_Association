import { Component, OnInit, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { AccountingEditor, Adherent } from '../models/planning.models';
import { PlanningApiService } from '../services/planning-api.service';
import { AppStateService } from '../services/app-state.service';
import { AdherentsService } from '../services/adherents.service';
import { NavService } from '../services/nav.service';
import { AppearanceService } from '../services/appearance.service';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { normalizeForSearch } from '../utils/text';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { screenRefresh } from '../utils/screen-refresh';

/** Fonctions proposées à la saisie (texte libre : toute autre fonction est acceptée). */
const FUNCTIONS = ['Président·e', 'Vice-président·e', 'Trésorier·e', 'Trésorier·e adjoint·e', 'Secrétaire', 'Secrétaire adjoint·e', 'Membre du bureau'];

/**
 * Administration › Bureau : composition du bureau de la saison affichée — qui en fait partie et avec quelle fonction.
 * Ajout (un adhérent de la saison), changement de fonction, retrait : PUT /api/adherents/{id}/bureau (administrateurs).
 * Les droits comptables sont associés au compte relié par un administrateur; à défaut, l'adresse e-mail de la fiche
 * reste utilisée si la correspondance est unique.
 * Affichage pour le bureau : Espace bureau › Suivi.
 * Smartphone : un bloc par membre — pastille, nom et corbeille sur une ligne, fonction puis droit comptable dessous.
 */
@Component({
  selector: 'section[app-bureau-team]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, PersonComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <section class="card set-card bureau-team">
      <div class="card-head"><h3>Composition du bureau</h3><span class="muted head-note">saison {{ state.seasonLabel }}</span></div>
      <div class="hint-box"><app-icon class="sm" name="briefcase"></app-icon><span>Les membres du bureau et leur fonction sont visibles du bureau
        (fiches adhérents, {{ nav.pathLabel('bureau', 'overview') }}). Le statut et la fonction ne donnent pas, à eux seuls, de droits dans l'application.
        Les droits viennent des groupes Microsoft 365 ; le droit de modifier la comptabilité se règle ci-dessous pour le compte relié à chaque fiche.</span></div>
      <div class="hint-box warn" *ngIf="!canEdit"><app-icon class="sm" name="lock"></app-icon><span>Saison en consultation seule : la composition
        du bureau ne peut plus y être modifiée.</span></div>
      <div class="card-body">
        <div class="skeleton" style="height: 48px" *ngIf="adherents.adherentsLoading && adherents.list.length === 0"></div>
        <p class="muted" *ngIf="state.isAdmin && editorsLoading">Chargement des comptes autorisés…</p>
        <p class="hint warn" *ngIf="state.isAdmin && editorsError">La liste des comptes n'a pas pu être actualisée ; leurs droits affichés peuvent être périmés.</p>
        <p class="muted" *ngIf="!adherents.adherentsLoading && team.length === 0">Personne ne fait encore partie du bureau pour cette saison.</p>
        <div class="team team-edit" *ngFor="let m of team; trackBy: state.trackById">
          <app-person [name]="adherents.adherentName(m)" [compact]="true"></app-person>
          <b class="team-name">{{ adherents.adherentName(m) }}</b>
          <!-- Smartphone : corbeille au bout de la ligne du nom, fonction dessous sur toute la largeur.
               Ordinateur : nom, fonction, corbeille sur une ligne. L'ordre du modèle suit l'ordre affiché (tabulation). -->
          <ng-container *ngIf="canEdit && appearance.isMobile" [ngTemplateOutlet]="removeButton" [ngTemplateOutletContext]="{ $implicit: m }"></ng-container>
          <input #fn type="text" class="input" [value]="m.bureauFunction || ''" maxlength="100" list="bureau-functions" [disabled]="!canEdit"
                 placeholder="Fonction (ex. Président·e)" [attr.aria-label]="'Fonction de ' + adherents.adherentName(m)"
                 (change)="setFunction(m, fn)" (keydown.enter)="fn.blur()" />
          <ng-container *ngIf="canEdit && !appearance.isMobile" [ngTemplateOutlet]="removeButton" [ngTemplateOutletContext]="{ $implicit: m }"></ng-container>
          <div class="team-accounting" *ngIf="state.isAdmin" [class.needs-match]="!accountingEditorFor(m)">
            <label>
              <input type="checkbox" class="switch accounting-switch" [checked]="accountingEditorFor(m)?.editor ?? false"
                     [disabled]="saving || editorsLoading || editorsError || !canEdit || !accountingEditorFor(m)"
                     [attr.aria-label]="'Autoriser ' + adherents.adherentName(m) + ' à modifier la comptabilité'"
                     (change)="setMemberEditor(m, $any($event.target).checked, $any($event.target))" />
              <span>Modifier la comptabilité</span>
            </label>
            <span class="team-accounting-hint" *ngIf="!editorsLoading && !editorsError && !accountingEditorFor(m)">
              {{ accountingMatchIssue(m) }}</span>
          </div>
        </div>
        <ng-template #removeButton let-m>
          <button type="button" class="icon-btn" (click)="remove(m)" [attr.aria-label]="'Retirer ' + adherents.adherentName(m) + ' du bureau'"
                  title="Retirer du bureau"><app-icon class="sm" name="trash"></app-icon></button>
        </ng-template>

        <div class="team-add" *ngIf="canEdit">
          <select class="input" [(ngModel)]="newId" aria-label="Adhérent à ajouter au bureau">
            <option [ngValue]="null">Ajouter un adhérent…</option>
            <option *ngFor="let a of candidates; trackBy: state.trackById" [ngValue]="a.id">{{ a.lastName }} {{ a.firstName }}</option>
          </select>
          <input type="text" class="input" [(ngModel)]="newFunction" maxlength="100" list="bureau-functions" placeholder="Fonction"
                 aria-label="Fonction au bureau" (keydown.enter)="add()" />
          <button type="button" class="btn primary" [disabled]="newId === null || saving" (click)="add()"><app-icon class="sm" name="plus"></app-icon>Ajouter</button>
        </div>
        <div class="accounting-orphans" *ngIf="state.isAdmin && orphanEditors.length">
          <h4>Droits comptables sans association unique</h4>
          <p class="hint">Les droits existants ne sont pas retirés automatiquement. Décochez un compte ici pour lui retirer le droit.</p>
          <label class="accounting-orphan" *ngFor="let e of orphanEditors; trackBy: trackEditor">
            <input type="checkbox" class="switch accounting-switch" [checked]="e.editor"
                   [disabled]="saving || editorsLoading || editorsError || !canEdit"
                   [attr.aria-label]="'Droit de modifier la comptabilité pour ' + e.displayName + ', sans association unique'"
                   (change)="setEditor(e, $any($event.target).checked, $any($event.target))" />
            <span>{{ e.displayName }} — sans membre du bureau correspondant de façon unique</span>
          </label>
        </div>
        <p class="hint" *ngIf="canEdit">La personne n'est pas dans la liste ?
          <button type="button" class="link" (click)="nav.go('bureau', 'adherents')">Créez d'abord sa fiche dans {{ nav.pathLabel('bureau', 'adherents') }} <app-icon class="sm" name="arrow"></app-icon></button></p>
        <datalist id="bureau-functions"><option *ngFor="let f of functions" [value]="f"></option></datalist>
      </div>
    </section>`
})
export class BureauTeamComponent implements OnInit {
  protected readonly state = inject(AppStateService);
  protected readonly adherents = inject(AdherentsService);
  protected readonly nav = inject(NavService);
  protected readonly appearance = inject(AppearanceService);
  private readonly api = inject(PlanningApiService);
  protected readonly functions = FUNCTIONS;

  newId: number | null = null;
  newFunction = '';
  saving = false;

  private source?: Adherent[];
  private teamCache: Adherent[] = [];
  private candidatesCache: Adherent[] = [];

  constructor() {
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : la liste est relue
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => {
      this.adherents.loadAdherents();
      this.loadEditors();
    });
  }

  ngOnInit(): void {
    this.adherents.loadAdherents();
    this.loadEditors();
  }

  editors: AccountingEditor[] = [];
  editorsLoading = false;
  editorsError = false;
  private orphanEditorsSource?: AccountingEditor[];
  private orphanEditorsTeam?: Adherent[];
  private orphanEditorsCache: AccountingEditor[] = [];

  trackEditor = (_: number, e: AccountingEditor): string => e.username;

  private loadEditors(): void {
    if (!this.state.isAdmin) {
      return;
    }
    this.editorsLoading = true;
    this.editorsError = false;
    this.api.accountingEditors().subscribe({
      next: (list) => {
        this.editors = list;
        this.editorsLoading = false;
        this.editorsError = false;
      },
      error: (e: HttpErrorResponse) => {
        this.editorsLoading = false;
        this.editorsError = true;
        this.state.onReadError(e);
      }
    });
  }

  setEditor(e: AccountingEditor, editor: boolean, box: HTMLInputElement): void {
    if (this.saving || this.editorsLoading || this.editorsError || !this.canEdit) {
      box.checked = e.editor;
      return;
    }
    this.saving = true;
    this.api.setAccountingEditor(e.username, editor).subscribe({
      next: (list) => {
        this.saving = false;
        this.editors = list;
        this.state.showToast(editor ? `${e.displayName} peut modifier la comptabilité` : `${e.displayName} ne fait plus que consulter la comptabilité`);
      },
      error: (err: HttpErrorResponse) => {
        this.saving = false;
        box.checked = e.editor;
        this.state.onWriteError(err);
      }
    });
  }

  setMemberEditor(member: Adherent, editor: boolean, box: HTMLInputElement): void {
    const account = this.accountingEditorFor(member);
    if (!account) {
      box.checked = false;
      return;
    }
    this.setEditor(account, editor, box);
  }

  accountingEditorFor(member: Adherent): AccountingEditor | undefined {
    const memberName = this.adherents.adherentName(member);
    const memberKey = this.normalizedMemberName(memberName);
    const linkedAccounts = this.editors.filter((account) => this.normalizedMemberName(account.memberName) === memberKey);
    if (linkedAccounts.length) {
      const matchingMembers = this.team.filter((candidate) =>
        this.normalizedMemberName(this.adherents.adherentName(candidate)) === memberKey);
      return matchingMembers.length === 1 && linkedAccounts.length === 1 ? linkedAccounts[0] : undefined;
    }

    const email = this.normalizedEmail(member.email);
    if (!email) {
      return undefined;
    }
    const matchingMembers = this.team.filter((candidate) => this.normalizedEmail(candidate.email) === email);
    if (matchingMembers.length !== 1) {
      return undefined;
    }
    const matchingAccounts = this.editors.filter((account) =>
      !account.memberName && this.normalizedEmail(account.username) === email);
    return matchingAccounts.length === 1 ? matchingAccounts[0] : undefined;
  }

  accountingMatchIssue(member: Adherent): string {
    const memberName = this.adherents.adherentName(member);
    const memberKey = this.normalizedMemberName(memberName);
    const linkedAccounts = this.editors.filter((account) => this.normalizedMemberName(account.memberName) === memberKey);
    if (linkedAccounts.length > 1) {
      return 'Plusieurs comptes sont reliés à cette fiche. Corrigez le lien dans Administration › Comptes, onglet Membres.';
    }
    if (linkedAccounts.length === 1) {
      const matchingMembers = this.team.filter((candidate) =>
        this.normalizedMemberName(this.adherents.adherentName(candidate)) === memberKey);
      return matchingMembers.length === 1 ? '' : 'Plusieurs fiches correspondent au membre relié. Vérifiez la composition du bureau.';
    }

    const email = this.normalizedEmail(member.email);
    if (!email) {
      return 'Aucun compte Microsoft 365 n’est relié à cette fiche. Reliez-le dans Administration › Comptes, onglet Membres.';
    }
    const matchingMembers = this.team.filter((candidate) => this.normalizedEmail(candidate.email) === email);
    if (matchingMembers.length > 1) {
      return 'Cette adresse e-mail figure sur plusieurs fiches du bureau.';
    }
    if (matchingMembers.length !== 1) {
      return 'Aucune fiche du bureau ne correspond à cette adresse e-mail.';
    }
    const matchingAccounts = this.editors.filter((account) => this.normalizedEmail(account.username) === email);
    if (matchingAccounts.length > 1) {
      return 'Plusieurs comptes de l’application correspondent à cette adresse e-mail.';
    }
    if (matchingAccounts.length === 1 && matchingAccounts[0].memberName) {
      return 'Le compte correspondant par e-mail est déjà relié à un autre membre.';
    }
    return 'Aucun compte de l’application ne correspond à cette adresse e-mail.';
  }

  get orphanEditors(): AccountingEditor[] {
    const team = this.team;
    if (this.orphanEditorsSource === this.editors && this.orphanEditorsTeam === team) {
      return this.orphanEditorsCache;
    }
    this.orphanEditorsSource = this.editors;
    this.orphanEditorsTeam = team;
    const matched = new Set(team.map((member) => this.accountingEditorFor(member)).filter((account) => account !== undefined));
    this.orphanEditorsCache = this.editors.filter((account) => account.editor && !matched.has(account));
    return this.orphanEditorsCache;
  }

  private normalizedEmail(value: string | null | undefined): string | null {
    const email = value?.trim().toLowerCase();
    return email || null;
  }

  private normalizedMemberName(value: string | null | undefined): string {
    return value ? normalizeForSearch(value.trim()) : '';
  }

  /** Composition modifiable : administrateur, saison en cours ou à venir. */
  get canEdit(): boolean {
    return this.state.isAdmin && this.state.canEditSeason;
  }

  /** Membres du bureau, dans l'ordre des fonctions proposées puis par nom (tableau mis en cache). */
  get team(): Adherent[] {
    this.refresh();
    return this.teamCache;
  }

  /** Adhérents de la saison qui ne font pas partie du bureau. */
  get candidates(): Adherent[] {
    this.refresh();
    return this.candidatesCache;
  }

  private refresh(): void {
    if (this.source === this.adherents.list) {
      return;
    }
    this.source = this.adherents.list;
    // Président·e, vice-président·e, trésorier·e (puis adjoint·e), secrétaire (puis adjoint·e), autres fonctions
    const rank = (a: Adherent) => {
      const fn = normalizeForSearch(a.bureauFunction);
      const adjoint = fn.includes('adjoint') ? 1 : 0;
      return fn.startsWith('presid') ? 0 : fn.startsWith('vice') ? 1 : fn.startsWith('tresor') ? 2 + adjoint
        : fn.startsWith('secret') ? 4 + adjoint : 6;
    };
    const byName = (a: Adherent, b: Adherent) => this.adherents.adherentName(a).localeCompare(this.adherents.adherentName(b), 'fr');
    this.teamCache = this.adherents.list.filter((a) => a.role === 'BUREAU').sort((a, b) => rank(a) - rank(b) || byName(a, b));
    this.candidatesCache = this.adherents.list.filter((a) => a.role !== 'BUREAU');
  }

  add(): void {
    const adherent = this.adherents.list.find((a) => a.id === this.newId);
    if (adherent) {
      this.save(adherent, true, this.newFunction, `${this.adherents.adherentName(adherent)} fait maintenant partie du bureau`, () => {
        this.newId = null;
        this.newFunction = '';
      });
    }
  }

  setFunction(m: Adherent, input: HTMLInputElement): void {
    const value = input.value.trim();
    if (value !== (m.bureauFunction ?? '')) {
      this.save(m, true, value, `Fonction de ${this.adherents.adherentName(m)} enregistrée`, undefined, () => (input.value = m.bureauFunction ?? ''));
    }
  }

  remove(m: Adherent): void {
    const name = this.adherents.adherentName(m);
    if (window.confirm(`Retirer ${name} du bureau ?\n\nSa fiche adhérent est conservée (statut « Membre actif »).`)) {
      this.save(m, false, '', `${name} ne fait plus partie du bureau`);
    }
  }

  private save(a: Adherent, member: boolean, fn: string, message: string, done?: () => void, failed?: () => void): void {
    if (!a.id || !this.canEdit) {
      return;
    }
    this.saving = true;
    this.api.setAdherentBureau(a.id, member, fn).subscribe({
      next: (saved) => {
        this.saving = false;
        this.adherents.list = this.adherents.list.map((x) => (x.id === saved.id ? saved : x));
        this.state.showToast(message);
        done?.();
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        failed?.();
        this.state.onWriteError(e);
      }
    });
  }
}
