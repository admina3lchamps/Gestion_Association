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
 * Les données sont celles des fiches adhérents (statut « Bureau » et fonction) ; elles ne donnent aucun droit dans
 * l'application. Affichage pour le bureau : Espace bureau › Suivi.
 * Smartphone : un bloc par membre — pastille, nom et corbeille sur une ligne, fonction dessous sur toute la largeur.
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
        (fiches adhérents, {{ nav.pathLabel('bureau', 'overview') }}). Cette liste ne donne <b>aucun droit</b> dans l'application : les droits viennent des
        groupes Microsoft 365.</span></div>
      <div class="hint-box warn" *ngIf="!canEdit"><app-icon class="sm" name="lock"></app-icon><span>Saison en consultation seule : la composition
        du bureau ne peut plus y être modifiée.</span></div>
      <div class="card-body">
        <div class="skeleton" style="height: 48px" *ngIf="adherents.adherentsLoading && adherents.list.length === 0"></div>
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
        <p class="hint" *ngIf="canEdit">La personne n'est pas dans la liste ?
          <button type="button" class="link" (click)="nav.go('bureau', 'adherents')">Créez d'abord sa fiche dans {{ nav.pathLabel('bureau', 'adherents') }} <app-icon class="sm" name="arrow"></app-icon></button></p>
        <datalist id="bureau-functions"><option *ngFor="let f of functions" [value]="f"></option></datalist>
      </div>
    </section>

    <section class="card set-card bureau-team" *ngIf="state.isAdmin">
      <div class="card-head"><h3>Modifier la comptabilité</h3></div>
      <div class="hint-box"><app-icon class="sm" name="lock"></app-icon><span>Le bureau <b>consulte</b> la comptabilité (une fois son onglet affiché) ;
        les administrateurs la modifient toujours. Cochez les comptes du bureau qui peuvent aussi la modifier — par exemple le ou la trésorier·e.
        Un compte qui n'est pas du bureau n'y a de toute façon pas accès.</span></div>
      <div class="card-body">
        <div class="skeleton" style="height: 48px" *ngIf="editorsLoading"></div>
        <p class="muted" *ngIf="!editorsLoading && editors.length === 0">Aucun compte connu pour le moment : ils apparaissent ici à leur première ouverture de l'application.</p>
        <label class="check-row" *ngFor="let e of editors; trackBy: trackEditor">
          <input type="checkbox" [checked]="e.editor" [disabled]="saving" (change)="setEditor(e, $any($event.target).checked, $any($event.target))" />
          <span>{{ e.displayName }}</span>
        </label>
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

  trackEditor = (_: number, e: AccountingEditor): string => e.username;

  private loadEditors(): void {
    if (!this.state.isAdmin) {
      return;
    }
    this.editorsLoading = true;
    this.api.accountingEditors().subscribe({
      next: (list) => {
        this.editors = list;
        this.editorsLoading = false;
      },
      error: () => (this.editorsLoading = false)
    });
  }

  setEditor(e: AccountingEditor, editor: boolean, box: HTMLInputElement): void {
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
