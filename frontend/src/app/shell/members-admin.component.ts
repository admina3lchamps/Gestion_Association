import { Component, DestroyRef, EventEmitter, OnInit, Output, inject, ChangeDetectionStrategy } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { Observable } from 'rxjs';
import { PlanningApiService } from '../services/planning-api.service';
import { AppStateService } from '../services/app-state.service';
import { NavService } from '../services/nav.service';
import { UndoService } from '../services/undo.service';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { AccountingEditor, AdminMember, AdminMembers, BureauLegacy } from '../models/planning.models';
import { dataWritten } from '../utils/item-writes';
import { screenRefresh } from '../utils/screen-refresh';
import { BUREAU_FUNCTIONS } from '../utils/bureau';

/** Poste au bureau, valeur de la liste d'une ligne : hors bureau, fonction proposée (« f:<rang> »), autre, sans fonction. */
const POST_NONE = '';
const POST_OTHER = '__other__';
const POST_NO_FUNCTION = '__nofn__';

/** Une ligne de la liste : le membre, et ses textes déjà composés (rien n'est recalculé dans le gabarit). */
interface MemberLine {
  member: AdminMember;
  /** « Compte : Alix Martin », « Aucun compte relié » */
  accounts: string;
  editors: AccountingEditor[];
  /** « 2 tâches, dont 1 à faire · 1 événement · 1 « À faire » · 3 présences notées » */
  charge: string;
  /** Ce dont il a la charge, en une phrase (« 2 tâches (dont 1 à faire), 1 événement et 1 « À faire » ») ; vide : rien */
  held: string;
  /** Ni charge, ni présence notée : ajouté par erreur, il peut être supprimé */
  deletable: boolean;
  /** Poste au bureau choisi dans la liste de la ligne (POST_NONE, « f:<rang> », POST_OTHER, POST_NO_FUNCTION) */
  post: string;
  /** Fonction saisie librement (« Autre… ») : celle qui est enregistrée si elle n'est pas dans la liste proposée */
  other: string;
}

/**
 * Administration › Comptes et bureau : une ligne par membre de la saison affichée, avec ses comptes, sa charge,
 * son poste au bureau et le droit de modifier la comptabilité pour chaque compte relié. Quatre actions sont
 * réservées à la saison en cours :
 *  - « Désactiver » / « Réactiver » : le membre garde ce dont il a la charge, mais n'est plus proposé comme responsable,
 *    ne compte plus dans les présences et n'est pas recopié dans la saison suivante ;
 *  - « Transférer… » : tout ce dont il a la charge passe à un autre membre actif (fenêtre qui dit combien) ;
 *  - « Remplacer… » : un nouvel arrivant prend sa place et sa charge, l'ancien est désactivé ;
 *  - « Supprimer » : seulement un membre qui n'a la charge de rien et aucune présence notée.
 * Une modification du membre s'annule par la flèche « Annuler » : la liste se relit alors. Les changements
 * de droit comptable et le masquage du rappel ne laissent qu'une mention dans l'Historique.
 * Chargé à la demande : seuls les administrateurs l'ouvrent.
 */
@Component({
  selector: 'section[app-members-admin]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, PersonComponent],
  templateUrl: './members-admin.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  host: { class: 'card set-card members-admin' }
})
export class MembersAdminComponent implements OnInit {
  protected readonly state = inject(AppStateService);
  protected readonly nav = inject(NavService);
  private readonly api = inject(PlanningApiService);
  private readonly undo = inject(UndoService);
  private readonly destroyRef = inject(DestroyRef);

  @Output() readonly memberLinksOpen = new EventEmitter<void>();

  /** Saison affichée ; absente tant que la liste n'a pas été lue */
  protected seasonLabel?: string;
  /** Lignes affichées : même tableau tant que le serveur n'a rien rendu de nouveau */
  protected lines: MemberLine[] = [];
  protected loaded = false;
  /** Lecture échouée : la carte propose de réessayer */
  protected loadFailed = false;
  /** Enregistrement en cours : les boutons attendent */
  protected saving = false;
  /** Fenêtre ouverte : transférer la charge d'un membre, ou le remplacer par un nouvel arrivant */
  protected dialog?: { kind: 'transfer' | 'replace'; line: MemberLine };
  /** Fenêtre « Transférer » : membres actifs qui peuvent reprendre la charge, et celui qui est choisi (identifiant) */
  protected takers: AdminMember[] = [];
  protected transferTo = '';
  /** Fenêtre « Remplacer » : nom du nouvel arrivant */
  protected newcomer = '';
  /** Refus du serveur, dit dans la fenêtre */
  protected refusal = '';
  /** Seule la réponse de la dernière demande s'applique */
  private requested = 0;
  /** Fonctions proposées pour le poste au bureau */
  protected readonly functions = BUREAU_FUNCTIONS;
  /** Membre dont la liste du poste est sur « Autre… », fonction pas encore saisie (gardé quand la liste est relue) */
  private otherFor?: number;
  /** Fonction saisie dans ce champ et refusée : gardée quand la liste est relue */
  private otherDraft?: string;
  /** Saison de la liste (son état « modifiable » vient de la liste des saisons) */
  private seasonId?: number;
  protected legacy?: BureauLegacy;
  protected editorsLoading = false;
  protected editorsError = false;
  protected orphanEditors: AccountingEditor[] = [];
  private editors: AccountingEditor[] = [];
  private editorsRequest = 0;
  private legacyRequest = 0;

  ngOnInit(): void {
    this.load();
    this.state.dashboardApplied.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(data => {
      if (data.season.id !== this.seasonId) this.load();
    });
    // Une liaison peut finir de s'enregistrer après la fermeture de « Gérer les comptes ».
    dataWritten.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(url => {
      if (url.startsWith('/api/member-links/')) this.load();
    });
    // Action annulée par la flèche « Annuler » : la liste affichée n'est plus celle du serveur
    this.undo.undone.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => this.load());
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : de même, hors d'un enregistrement en cours
    screenRefresh.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => {
      if (!this.saving) {
        this.load();
      }
    });
  }

  protected load(): void {
    const season = this.state.season?.id;
    if (season == null || !this.state.isAdmin || this.state.dashboardSeasonChanging) return;
    if (season !== this.seasonId) {
      this.seasonId = season;
      this.seasonLabel = undefined;
      this.loaded = false;
      this.lines = [];
      this.editors = [];
      this.orphanEditors = [];
      this.legacy = undefined;
      this.dialog = undefined;
      this.otherFor = undefined;
      this.otherDraft = undefined;
    }
    this.loadFailed = false;
    const request = ++this.requested;
    this.api.getAdminMembers(season).subscribe({
      next: (list) => {
        if (request === this.requested) {
          this.apply(list);
        }
      },
      error: (e: HttpErrorResponse) => {
        if (request === this.requested) {
          this.loadFailed = true;
          this.state.onReadError(e);
        }
      }
    });
    this.loadEditors();
    const legacyRequest = ++this.legacyRequest;
    this.api.getBureauLegacy(season).subscribe({
      next: legacy => {
        if (legacyRequest === this.legacyRequest) this.legacy = legacy;
      },
      error: (e: HttpErrorResponse) => {
        if (legacyRequest === this.legacyRequest) this.state.onReadError(e);
      }
    });
  }

  private apply(list: AdminMembers): void {
    this.loaded = true;
    this.loadFailed = false;
    this.seasonLabel = list.seasonLabel;
    this.lines = list.members.map((member) => lineOf(member));
    this.matchEditors();
    const other = this.lines.find((l) => l.member.id === this.otherFor);
    if (other) {
      other.post = POST_OTHER;
      other.other = this.otherDraft ?? other.other;
    } else {
      this.otherFor = undefined;
      this.otherDraft = undefined;
    }
    const open = this.dialog;
    if (open) {
      // Fenêtre restée ouverte après un refus : elle suit la liste relue (membre disparu : elle se ferme)
      const line = this.lines.find((l) => l.member.id === open.line.member.id);
      if (!line) {
        this.dialog = undefined;
        return;
      }
      this.dialog = { kind: open.kind, line };
      this.takers = this.takersOf(line.member);
      if (!this.takers.some((t) => String(t.id) === this.transferTo)) {
        this.transferTo = '';
      }
    }
  }

  private takersOf(member: AdminMember): AdminMember[] {
    return this.lines.map((l) => l.member).filter((m) => !m.inactive && m.id !== member.id);
  }

  protected trackLine(_index: number, line: MemberLine): number {
    return line.member.id;
  }

  protected trackMember(_index: number, member: AdminMember): number {
    return member.id;
  }

  protected trackEditor(_index: number, editor: AccountingEditor): string {
    return editor.username;
  }

  private loadEditors(): void {
    const request = ++this.editorsRequest;
    this.editorsLoading = true;
    this.editorsError = false;
    this.api.accountingEditors(this.seasonId).subscribe({
      next: editors => {
        if (request !== this.editorsRequest) return;
        this.editorsLoading = false;
        this.editors = editors;
        this.matchEditors();
      },
      error: (e: HttpErrorResponse) => {
        if (request !== this.editorsRequest) return;
        this.editorsLoading = false;
        this.editorsError = true;
        this.state.onReadError(e);
      }
    });
  }

  /** Le serveur ne donne un memberId qu'aux comptes reliés à un membre du bureau de cette saison. */
  private matchEditors(): void {
    const byId = new Map<number, MemberLine>();
    for (const line of this.lines) {
      line.editors = [];
      if (line.member.bureau) byId.set(line.member.id, line);
    }
    this.orphanEditors = [];
    for (const account of this.editors) {
      const line = account.memberId == null ? undefined : byId.get(account.memberId);
      if (line) line.editors.push(account);
      else if (account.editor) this.orphanEditors.push(account);
    }
  }

  protected setEditor(account: AccountingEditor, box: HTMLInputElement): void {
    const editor = box.checked;
    if (this.saving || this.editorsLoading || this.editorsError || this.state.readOnlyView
        || (editor && (!this.bureauEditable || account.memberId == null))) {
      box.checked = account.editor;
      return;
    }
    this.saving = true;
    const request = ++this.editorsRequest;
    this.api.setAccountingEditor(account.username, editor, this.seasonId).subscribe({
      next: editors => {
        this.saving = false;
        if (request === this.editorsRequest) {
          this.editors = editors;
          this.matchEditors();
        } else {
          this.loadEditors();
        }
        this.state.showToast(editor ? `${account.displayName} peut modifier la comptabilité` : `${account.displayName} ne fait plus que consulter la comptabilité`);
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        box.checked = account.editor;
        this.state.onWriteError(e);
        this.loadEditors();
      }
    });
  }

  protected setLegacyDismissed(dismissed: boolean): void {
    if (this.saving || !this.state.isAdmin || this.state.readOnlyView) return;
    this.saving = true;
    const request = ++this.legacyRequest;
    this.api.setBureauLegacyDismissed(dismissed, this.seasonId).subscribe({
      next: legacy => {
        this.saving = false;
        if (request === this.legacyRequest) this.legacy = legacy;
        else this.load();
        this.state.showToast(dismissed ? 'Rappel des anciennes fonctions masqué' : 'Rappel des anciennes fonctions affiché de nouveau');
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  // ===== Poste au bureau =====

  /** Saison de la liste modifiable (pas terminée), hors « Vue comme une personne » et lecture seule. */
  protected get bureauEditable(): boolean {
    return this.state.isAdmin && this.state.canEditSeason && !this.state.dashboardSeasonChanging;
  }

  /** La liste du poste de la ligne est inerte : saison terminée, ou membre désactivé qui n'est pas au bureau. */
  protected postLocked(line: MemberLine): boolean {
    return !this.bureauEditable || (line.member.inactive && !line.member.bureau);
  }

  /** Pourquoi la liste du poste est inerte (bulle) ; vide : elle ne l'est pas. */
  protected postLockReason(line: MemberLine): string {
    if (!this.bureauEditable) {
      return 'Saison en consultation seule : le bureau ne peut plus y être modifié';
    }
    return line.member.inactive && !line.member.bureau ? 'Membre désactivé : réactivez-le pour qu\'il entre au bureau' : '';
  }

  /** Choix dans la liste du poste : écrit aussitôt, sauf « Autre… » (la fonction se saisit d'abord). */
  protected choosePost(line: MemberLine, value: string, select: HTMLSelectElement): void {
    const m = line.member;
    if (this.saving || this.postLocked(line)) {
      select.value = line.post;
      return;
    }
    if (value === POST_OTHER) {
      this.otherFor = m.id;
      this.otherDraft = undefined;
      line.post = POST_OTHER;
      line.other = m.bureau && m.bureauFunction && !BUREAU_FUNCTIONS.includes(m.bureauFunction) ? m.bureauFunction : '';
      // Le champ vient d'apparaître : il reçoit le focus
      setTimeout(() => document.getElementById(`ma-post-other-${m.id}`)?.focus());
      return;
    }
    this.otherFor = undefined;
    this.otherDraft = undefined;
    if (value === POST_NONE) {
      if (m.bureau) {
        this.writePost(line, select, false, null, `« ${m.name} » ne fait plus partie du bureau`);
      } else {
        line.post = POST_NONE;
      }
      return;
    }
    if (value === POST_NO_FUNCTION) {
      this.writePost(line, select, true, null, `« ${m.name} » est au bureau sans fonction`);
      return;
    }
    const fn = value.startsWith('f:') ? BUREAU_FUNCTIONS[Number(value.slice(2))] : undefined;
    if (fn !== undefined && !(m.bureau && m.bureauFunction === fn)) {
      this.writePost(line, select, true, fn, m.bureau ? `Fonction de « ${m.name} » : ${fn}` : `« ${m.name} » entre au bureau (${fn})`);
    } else {
      this.cancelOther(line);
      select.value = line.post;
    }
  }

  /** Fonction saisie après « Autre… » (Entrée ou sortie du champ) ; vide : rien n'est écrit. */
  protected setOther(line: MemberLine, input: HTMLInputElement, select: HTMLSelectElement): void {
    const m = line.member;
    const fn = input.value.trim();
    if (!fn || this.saving || this.postLocked(line) || (m.bureau && m.bureauFunction === fn)) {
      return;
    }
    line.other = fn;
    this.otherDraft = fn;
    this.writePost(line, select, true, fn, m.bureau ? `Fonction de « ${m.name} » : ${fn}` : `« ${m.name} » entre au bureau (${fn})`);
  }

  /**
   * Échap dans le champ « Autre… » : la saisie est abandonnée — champ et liste reviennent au poste enregistré, rien
   * n'est envoyé (la fonction libre déjà enregistrée reste dans le champ, que la sortie du foyer n'enregistre donc pas).
   */
  protected escapeOther(line: MemberLine, input: HTMLInputElement, select: HTMLSelectElement): void {
    this.cancelOther(line);
    // La valeur liée (`l.other`) peut ne pas avoir changé : Angular ne récrirait pas le champ
    input.value = line.other;
    select.value = line.post;
    input.blur();
  }

  /** La liste revient au poste enregistré (Échap, choix sans effet, refus du serveur). */
  protected cancelOther(line: MemberLine): void {
    if (this.otherFor === line.member.id) {
      this.otherFor = undefined;
      this.otherDraft = undefined;
    }
    const saved = lineOf(line.member);
    line.post = saved.post;
    line.other = saved.other;
  }

  /**
   * PUT /api/admin/members/{id}/bureau ; la réponse est la liste à jour (la ligne garde sa place : l'ordre des membres
   * ne dépend pas du bureau). Refus (saison terminée, membre désactivé, fonction trop longue) : message du serveur, la
   * liste revient au poste enregistré et se relit.
   */
  private writePost(line: MemberLine, select: HTMLSelectElement, bureau: boolean, fn: string | null, done: string): void {
    this.saving = true;
    const request = ++this.requested;
    this.api.setMemberBureau(line.member.id, bureau, fn).subscribe({
      next: (list) => {
        this.saving = false;
        this.otherFor = undefined;
        this.otherDraft = undefined;
        if (request === this.requested) {
          this.apply(list);
          this.loadEditors();
        }
        this.state.showToast(done);
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
        if (this.otherFor !== line.member.id) {
          this.cancelOther(line);
          select.value = line.post;
        }
        this.load();
      }
    });
  }

  // ===== Désactiver, réactiver, supprimer =====

  /** « Désactiver » (après une confirmation qui dit ce que le membre garde) ou « Réactiver ». */
  protected toggle(line: MemberLine): void {
    const m = line.member;
    if (m.inactive) {
      this.write(this.api.setMemberInactive(m.id, false), `Fiche de « ${m.name} » réactivée`);
      return;
    }
    const kept = line.held ? `Ce membre garde ce dont il a la charge (${line.held}), le temps de la transférer.` : 'Ce membre n\'a la charge de rien.';
    if (window.confirm(`Désactiver « ${m.name} » ?\n\n${kept} Il n'est plus proposé comme responsable, ne compte plus dans les présences `
      + 'et ne sera pas recopié dans la saison suivante.')) {
      this.write(this.api.setMemberInactive(m.id, true), `Fiche de « ${m.name} » désactivée`);
    }
  }

  protected remove(line: MemberLine): void {
    const m = line.member;
    if (window.confirm(`Supprimer « ${m.name} » ?\n\nCe membre n'a la charge de rien et aucune présence n'est notée pour lui.`)) {
      this.write(this.api.deleteAdminMember(m.id), `Fiche de « ${m.name} » supprimée`);
    }
  }

  // ===== Transférer, remplacer : fenêtres =====

  protected openTransfer(line: MemberLine): void {
    this.dialog = { kind: 'transfer', line };
    this.takers = this.takersOf(line.member);
    this.transferTo = '';
    this.refusal = '';
  }

  protected openReplace(line: MemberLine): void {
    this.dialog = { kind: 'replace', line };
    this.newcomer = '';
    this.refusal = '';
  }

  /** Clic à côté de la fenêtre : elle ne se ferme que si rien n'y a été choisi ni saisi (un nom tapé ne se perd pas ainsi). */
  protected dismissDialog(): void {
    if (!this.dialogReady) {
      this.closeDialog();
    }
  }

  /** Fermeture de la fenêtre ; pendant un enregistrement, elle attend la réponse. */
  protected closeDialog(): void {
    if (!this.saving) {
      this.dialog = undefined;
      this.refusal = '';
    }
  }

  protected get dialogTitle(): string {
    const d = this.dialog;
    return !d ? '' : d.kind === 'transfer' ? `Transférer la charge de ${d.line.member.name}` : `Remplacer ${d.line.member.name} par un nouvel arrivant`;
  }

  /** Un repreneur est choisi, ou le nom du nouvel arrivant est saisi. */
  protected get dialogReady(): boolean {
    return this.dialog?.kind === 'transfer' ? !!this.transferTo : !!this.newcomer.trim();
  }

  protected confirmDialog(): void {
    const d = this.dialog;
    if (!d || !this.dialogReady) {
      return;
    }
    const m = d.line.member;
    if (d.kind === 'transfer') {
      const to = this.takers.find((t) => String(t.id) === this.transferTo);
      if (to) {
        this.write(this.api.transferMemberCharge(m.id, to.id), `Charge de « ${m.name} » transférée à « ${to.name} »`);
      }
    } else {
      const name = this.newcomer.trim();
      this.write(this.api.replaceMember(m.id, name), `« ${name} » remplace « ${m.name} »`);
    }
  }

  /**
   * Enregistre ; la réponse est la liste à jour. Les données de la saison (présences, listes de responsables, tâches)
   * sont relues : elles dépendent de l'état des membres. Refus : dit dans la fenêtre ouverte, sinon en message ; la
   * liste est relue, elle n'est peut-être plus celle du serveur.
   */
  private write(call: Observable<AdminMembers>, done: string): void {
    if (this.saving || !this.state.season?.current || !this.bureauEditable) {
      return;
    }
    this.saving = true;
    this.refusal = '';
    const request = ++this.requested;
    call.subscribe({
      next: (list) => {
        this.saving = false;
        this.dialog = undefined;
        if (request === this.requested) {
          this.apply(list);
          this.loadEditors();
        }
        this.state.showToast(done);
        this.state.loadDashboard();
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        const message = e.status === 400 || e.status === 409 ? this.state.serverMessage(e) : '';
        if (message && this.dialog) {
          this.refusal = message;
        } else {
          this.state.onWriteError(e);
        }
        this.load();
      }
    });
  }
}

function lineOf(member: AdminMember): MemberLine {
  const parts = [tasksText(member, false), eventsText(member), todosText(member)].filter(Boolean);
  const accounts = (member.linkedAccounts ?? []).map((a) => a.displayName);
  const listed = member.bureauFunction ? BUREAU_FUNCTIONS.indexOf(member.bureauFunction) : -1;
  const noted = member.attendances === 0 ? '' : member.attendances === 1 ? '1 présence notée' : `${member.attendances} présences notées`;
  const sentence = [tasksText(member, true), eventsText(member), todosText(member)].filter(Boolean);
  return {
    member,
    editors: [],
    accounts: accounts.length === 0 ? 'Aucun compte relié'
      : (accounts.length === 1 ? 'Compte : ' : 'Comptes : ') + accounts.join(', '),
    charge: parts.length === 0 ? (noted ? `N'a la charge de rien · ${noted}` : 'N\'a la charge de rien, aucune présence notée')
      : [...parts, noted].filter(Boolean).join(' · '),
    held: sentence.length < 2 ? sentence.join('') : `${sentence.slice(0, -1).join(', ')} et ${sentence[sentence.length - 1]}`,
    deletable: parts.length === 0 && member.attendances === 0,
    post: !member.bureau ? POST_NONE : listed >= 0 ? `f:${listed}` : member.bureauFunction ? POST_OTHER : POST_NO_FUNCTION,
    other: member.bureau && member.bureauFunction && listed < 0 ? member.bureauFunction : ''
  };
}

/** « 2 tâches, dont 1 à faire » dans la ligne ; « 2 tâches (dont 1 à faire) » dans une phrase. */
function tasksText(m: AdminMember, sentence: boolean): string {
  if (m.tasks === 0) {
    return '';
  }
  const tasks = m.tasks === 1 ? '1 tâche' : `${m.tasks} tâches`;
  if (m.openTasks === m.tasks) {
    return `${tasks} à faire`;
  }
  if (m.openTasks === 0) {
    return `${tasks} ${m.tasks === 1 ? 'faite' : 'faites'}`;
  }
  return sentence ? `${tasks} (dont ${m.openTasks} à faire)` : `${tasks}, dont ${m.openTasks} à faire`;
}

function eventsText(m: AdminMember): string {
  return m.events === 0 ? '' : m.events === 1 ? '1 événement' : `${m.events} événements`;
}

function todosText(m: AdminMember): string {
  return m.todos === 0 ? '' : `${m.todos} « À faire »`;
}
