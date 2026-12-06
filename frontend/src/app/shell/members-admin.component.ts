import { Component, DestroyRef, OnInit, inject, ChangeDetectionStrategy } from '@angular/core';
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
import { AdminMember, AdminMembers } from '../models/planning.models';
import { screenRefresh } from '../utils/screen-refresh';

/** Une ligne de la liste : le membre, et ses textes déjà composés (rien n'est recalculé dans le gabarit). */
interface MemberLine {
  member: AdminMember;
  /** « Compte : Alix Martin », « Aucun compte relié » */
  accounts: string;
  /** « 2 tâches, dont 1 à faire · 1 événement · 1 « À faire » · 3 présences notées » */
  charge: string;
  /** Ce dont il a la charge, en une phrase (« 2 tâches (dont 1 à faire), 1 événement et 1 « À faire » ») ; vide : rien */
  held: string;
  /** Ni charge, ni présence notée : ajouté par erreur, il peut être supprimé */
  deletable: boolean;
}

/**
 * Administration › Comptes, carte « Membres » (administrateurs seulement ; le serveur refuse les autres) : les membres
 * de la saison en cours, leur compte relié et ce dont chacun a la charge, avec quatre actions —
 *  - « Désactiver » / « Réactiver » : le membre garde ce dont il a la charge, mais n'est plus proposé comme responsable,
 *    ne compte plus dans les présences et n'est pas recopié dans la saison suivante ;
 *  - « Transférer… » : tout ce dont il a la charge passe à un autre membre actif (fenêtre qui dit combien) ;
 *  - « Remplacer… » : un nouvel arrivant prend sa place et sa charge, l'ancien est désactivé ;
 *  - « Supprimer » : seulement un membre qui n'a la charge de rien et aucune présence notée.
 * Chaque écriture rend la liste à jour et est une seule action de l'Historique (elle s'annule par la flèche
 * « Annuler » : la liste se relit alors). Un refus est dit dans la fenêtre, qui reste ouverte avec ses choix.
 * Chargé à la demande (`settings-menu`) : seuls les administrateurs l'ouvrent.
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

  /** Saison en cours ; absente tant que la liste n'a pas été lue */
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

  ngOnInit(): void {
    this.load();
    // Action annulée par la flèche « Annuler » : la liste affichée n'est plus celle du serveur
    this.undo.undone.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => this.load());
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : de même, hors d'un enregistrement en cours
    screenRefresh.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => {
      if (!this.saving) {
        this.load();
      }
    });
  }

  /** GET /api/admin/members. */
  protected load(): void {
    const request = ++this.requested;
    this.api.getAdminMembers().subscribe({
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
  }

  private apply(list: AdminMembers): void {
    this.loaded = true;
    this.loadFailed = false;
    this.seasonLabel = list.seasonLabel;
    this.lines = list.members.map((member) => lineOf(member));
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

  // ===== Désactiver, réactiver, supprimer =====

  /** « Désactiver » (après une confirmation qui dit ce que le membre garde) ou « Réactiver ». */
  protected toggle(line: MemberLine): void {
    const m = line.member;
    if (m.inactive) {
      this.write(this.api.setMemberInactive(m.id, false), `« ${m.name} » réactivé(e)`);
      return;
    }
    const kept = line.held ? `Ce membre garde ce dont il a la charge (${line.held}), le temps de la transférer.` : 'Ce membre n\'a la charge de rien.';
    if (window.confirm(`Désactiver « ${m.name} » ?\n\n${kept} Il n'est plus proposé comme responsable, ne compte plus dans les présences `
      + 'et ne sera pas recopié dans la saison suivante.')) {
      this.write(this.api.setMemberInactive(m.id, true), `« ${m.name} » désactivé(e)`);
    }
  }

  protected remove(line: MemberLine): void {
    const m = line.member;
    if (window.confirm(`Supprimer « ${m.name} » ?\n\nCe membre n'a la charge de rien et aucune présence n'est notée pour lui.`)) {
      this.write(this.api.deleteAdminMember(m.id), `« ${m.name} » supprimé(e)`);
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
    if (this.saving) {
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
  const noted = member.attendances === 0 ? '' : member.attendances === 1 ? '1 présence notée' : `${member.attendances} présences notées`;
  const sentence = [tasksText(member, true), eventsText(member), todosText(member)].filter(Boolean);
  return {
    member,
    accounts: member.accounts.length === 0 ? 'Aucun compte relié'
      : (member.accounts.length === 1 ? 'Compte : ' : 'Comptes : ') + member.accounts.join(', '),
    charge: parts.length === 0 ? (noted ? `N'a la charge de rien · ${noted}` : 'N\'a la charge de rien, aucune présence notée')
      : [...parts, noted].filter(Boolean).join(' · '),
    held: sentence.length < 2 ? sentence.join('') : `${sentence.slice(0, -1).join(', ')} et ${sentence[sentence.length - 1]}`,
    deletable: parts.length === 0 && member.attendances === 0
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
