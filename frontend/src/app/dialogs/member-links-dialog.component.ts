import { Component, EventEmitter, Input, Output, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from '../services/planning-api.service';
import { AppStateService } from '../services/app-state.service';
import { MyTasksService } from '../services/my-tasks.service';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { AccountLink, MemberChoice, MemberLinks } from '../models/planning.models';

/**
 * Fenêtre « Comptes Microsoft 365 et membres » (administrateurs, Paramètres › Comptes) : relie chaque compte à la
 * personne d'un membre de la saison en cours (`personId` choisi dans `choices`, jamais par le nom), modifie son nom
 * affiché et son adresse e-mail (PUT/DELETE /api/member-links/…). Un ancien choix de la personne jamais confirmé
 * (`status: 'user'`) est sans effet : le compte s'affiche non relié. Un lien confirmé qui ne désigne plus aucun membre
 * de la saison en cours (`needsRelink`) est signalé « à relier de nouveau ».
 * Entrée : memberLinks (liste lue par AppComponent.openMemberLinks avant l'ouverture) ; sortie : closed.
 */
@Component({
  selector: 'div[app-member-links-dialog]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, PersonComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './member-links-dialog.component.html'
})
export class MemberLinksDialogComponent {
  protected readonly state = inject(AppStateService);
  protected readonly myTasks = inject(MyTasksService);
  private readonly api = inject(PlanningApiService);

  /** Fermeture de la fenêtre (✕ ou « Fermer ») */
  @Output() readonly closed = new EventEmitter<void>();

  /** Comptes et membres (lus par AppComponent avant l'ouverture, puis relus ici après chaque modification) */
  @Input() memberLinks?: MemberLinks;

  /** Formulaire « Ajouter un compte » (personne pas encore connectée) ; `personId` : membre choisi */
  newLink: { username: string; displayName: string; personId: number | null } = { username: '', displayName: '', personId: null };
  /** Compte dont le nom d'affichage est en cours de modification, et nouveau nom */
  renamingUser?: string;
  renameValue = '';
  /** Compte dont l'adresse e-mail est en cours de modification, et nouvelle adresse */
  emailEditUser?: string;
  emailValue = '';

  /** trackBy de la liste des comptes. */
  trackByUsername(_: number, a: AccountLink): string {
    return a.username;
  }

  /** trackBy des membres proposés. */
  trackChoice(_: number, c: MemberChoice): number {
    return c.personId;
  }

  /** Lien confirmé par un administrateur et toujours valable (ni ancien choix non confirmé, ni lien à relier). */
  isConfirmed(a: AccountLink): boolean {
    return a.linked && a.status === 'admin' && !a.needsRelink;
  }

  /**
   * Valeur de la liste : « p:<personne> » (membre relié), « __none__ » (pas membre), « __relink__ » (lien à relier de
   * nouveau, choix inerte), sinon « » (non relié — un ancien choix non confirmé de la personne compris).
   */
  linkSelectValue(a: AccountLink): string {
    if (!a.linked || a.status !== 'admin') {
      return '';
    }
    if (a.needsRelink) {
      return '__relink__';
    }
    if (a.personId == null) {
      return a.memberName ? '__relink__' : '__none__';
    }
    return this.memberLinks?.choices.some((c) => c.personId === a.personId) ? `p:${a.personId}` : '__relink__';
  }

  /** '' : retirer le lien ; '__none__' : pas membre de l'association ; « p:<personne> » : membre choisi (confirmé). */
  setAccountLink(a: AccountLink, value: string): void {
    if (value === '__relink__') {
      return;
    }
    const choice = value.startsWith('p:') ? this.memberLinks?.choices.find((c) => `p:${c.personId}` === value) : undefined;
    if (value.startsWith('p:') && !choice) {
      return;
    }
    const request = value === '' ? this.api.removeMemberLink(a.username)
      : this.api.setMemberLink(a.username, choice ? choice.personId : null);
    request.subscribe({
      next: (links) => {
        this.memberLinks = links;
        this.state.showToast(value === '' ? `Lien retiré pour ${a.displayName}`
          : `${a.displayName} : ${choice ? choice.name : 'pas membre de l\'association'} (confirmé)`);
        this.refreshMyTasksIfMine(a.username);
      },
      error: (e: HttpErrorResponse) => {
        this.state.showToast(e.error?.message ?? "Erreur lors de l'enregistrement");
        this.api.getMemberLinks().subscribe({ next: (links) => (this.memberLinks = links) });
      }
    });
  }

  /** Ajoute un compte saisi à la main, relié à un membre (PUT /api/member-links/{username}). */
  addAccountLink(): void {
    const n = this.newLink;
    const choice = this.memberLinks?.choices.find((c) => c.personId === n.personId);
    if (!choice) {
      return;
    }
    this.api.setMemberLink(n.username.trim(), choice.personId, n.displayName.trim()).subscribe({
      next: (links) => {
        this.memberLinks = links;
        this.state.showToast(`${n.displayName.trim()} relié(e) à ${choice.name}`);
        this.newLink = { username: '', displayName: '', personId: null };
      },
      error: (e: HttpErrorResponse) => this.state.showToast(e.error?.message ?? "Erreur lors de l'enregistrement")
    });
  }

  /** Passe le nom du compte en modification. */
  startRenameAccount(a: AccountLink): void {
    this.renamingUser = a.username;
    this.renameValue = a.displayName;
  }

  /** Nom vide : retour au nom Microsoft 365. */
  saveAccountName(a: AccountLink): void {
    this.api.renameAccount(a.username, this.renameValue.trim()).subscribe({
      next: (links) => {
        this.memberLinks = links;
        this.renamingUser = undefined;
        this.state.showToast('Nom d\'affichage enregistré');
      },
      error: (e: HttpErrorResponse) => this.state.showToast(e.error?.message ?? "Erreur lors de l'enregistrement")
    });
  }

  /** Passe l'adresse e-mail du compte en modification. */
  startEditAccountEmail(a: AccountLink): void {
    this.emailEditUser = a.username;
    this.emailValue = a.externalEmail ?? '';
  }

  /** Adresse vide : retour à l'adresse Entra (si elle existe). */
  saveAccountEmail(a: AccountLink): void {
    this.api.setAccountEmail(a.username, this.emailValue.trim()).subscribe({
      next: (links) => {
        this.memberLinks = links;
        this.emailEditUser = undefined;
        this.state.showToast('Adresse e-mail enregistrée');
      },
      error: (e: HttpErrorResponse) => this.state.showToast(e.error?.message ?? "Erreur lors de l'enregistrement")
    });
  }

  /** Origine de l'adresse e-mail d'un compte (affichée en petit). */
  emailSourceLabel(source?: string | null): string {
    switch (source) {
      case 'entra': return 'Microsoft 365';
      case 'user': return 'saisie par la personne';
      case 'admin': return 'saisie par un administrateur';
      default: return '';
    }
  }

  /** Retire le compte de la liste après confirmation (DELETE /api/member-links/{username}/account). */
  deleteAccount(a: AccountLink): void {
    if (!window.confirm(`Supprimer le compte « ${a.displayName} » de la liste ?\n\nSon lien avec un membre est retiré. `
      + 'S\'il ouvre de nouveau l\'application, il réapparaîtra (sans lien).')) {
      return;
    }
    this.api.deleteAccount(a.username).subscribe({
      next: (links) => {
        this.memberLinks = links;
        this.state.showToast(`Compte « ${a.displayName} » supprimé de la liste`);
        this.refreshMyTasksIfMine(a.username);
      },
      error: (e: HttpErrorResponse) => this.state.showToast(e.error?.message ?? 'Erreur lors de la suppression')
    });
  }

  /** Lien de son propre compte modifié : « Mes tâches » relu. */
  private refreshMyTasksIfMine(username: string): void {
    if (this.state.me?.username?.toLowerCase() === username.toLowerCase()) {
      this.api.getMyTasks().subscribe({ next: (mine) => (this.myTasks.data = mine), error: () => undefined });
    }
  }
}
