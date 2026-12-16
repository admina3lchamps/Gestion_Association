import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Subject, debounceTime } from 'rxjs';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { CurrentUser, OwnChange } from '../models/planning.models';
import { dataWritten } from '../utils/item-writes';

interface UndoChoice extends OwnChange {
  when: string;
}

interface UndoMenu {
  choices?: UndoChoice[];
}

/**
 * Bouton « Annuler » de la barre du haut (injecté sous le nom `undo`) : chacun annule ses propres actions des
 * 24 dernières heures. Une seule action suffit pour afficher la flèche ; les dix choix sont relus à chaque
 * ouverture, même juste après une écriture. Le serveur vérifie de nouveau l'action choisie à la confirmation.
 */
@Injectable({ providedIn: 'root' })
export class UndoService {
  menu?: UndoMenu;
  private availableFor?: CurrentUser;
  /** Annulation en cours (bouton inactif) */
  busy = false;
  /** Une annulation vient de réussir : données à relire */
  readonly undone = new Subject<void>();

  private requested = 0;

  constructor(private api: PlanningApiService, private state: AppStateService) {
    dataWritten.subscribe(() => {
      this.requested++;
      if (this.menu) this.openMenu();
    });
    dataWritten.pipe(debounceTime(500)).subscribe(() => {
      if (!this.menu) this.refresh();
    });
  }

  /** Bouton affiché : une action à annuler, hors lecture seule et hors « Vue comme une personne ». */
  get available(): boolean {
    return !!this.state.me && this.availableFor === this.state.me && !this.state.accountLeft
      && !this.state.readOnlyView && !this.state.readOnlyBlocked;
  }

  /** Relit ma dernière action annulable ; seule la dernière réponse s'applique. */
  refresh(): void {
    const request = ++this.requested;
    const me = this.state.me;
    if (!this.available) this.closeMenu();
    if (!me || me.viewAsUser || this.state.accountLeft) {
      this.availableFor = undefined;
      return;
    }
    if (this.menu) {
      this.openMenu();
      return;
    }
    this.api.getLastOwnChange().subscribe({
      next: (change) => {
        if (request === this.requested) this.availableFor = change ? me : undefined;
      },
      error: (e: HttpErrorResponse) => {
        if (request === this.requested) this.state.onReadError(e);
      }
    });
  }

  openMenu(): void {
    if (this.busy || !this.available) return;
    this.requested++;
    const menu: UndoMenu = {};
    this.menu = menu;
    this.api.getRecentOwnChanges().subscribe({
      next: (changes) => {
        if (this.menu !== menu || !this.available) return;
        if (!changes.length) {
          this.closeMenu();
          this.availableFor = undefined;
          this.state.showToast('Aucune modification à annuler.');
          return;
        }
        menu.choices = changes.map(change => ({ ...change, when: UndoService.when(change.createdAt) }));
      },
      error: (e: HttpErrorResponse) => {
        if (this.menu !== menu) return;
        this.closeMenu();
        this.state.onReadError(e);
      }
    });
  }

  closeMenu(): void {
    this.menu = undefined;
  }

  undo(change: UndoChoice): void {
    if (this.busy || !this.available || !this.menu?.choices?.includes(change)) return;
    if (!window.confirm(`Annuler cette modification ?\n\n« ${change.label} »\n${change.when}`)) return;
    this.closeMenu();
    this.busy = true;
    const me = this.state.me;
    this.api.undoOwnChange(change.id).subscribe({
      next: (result) => {
        this.busy = false;
        if (this.state.me !== me || this.state.accountLeft) return;
        this.availableFor = result.next ? me : undefined;
        this.state.showToast(`Action annulée : ${change.label}`);
        this.undone.next();
      },
      error: (e: HttpErrorResponse) => {
        this.busy = false;
        if (this.state.me !== me || this.state.accountLeft) return;
        if (e.status === 409 || e.status === 404) {
          this.state.showToast(e.error?.message ?? 'Cette action ne peut plus être annulée.');
        } else {
          this.state.onWriteError(e);
        }
        this.refresh();
      }
    });
  }

  /** Les secondes distinguent deux modifications successives de la même minute. */
  private static when(iso: string): string {
    const date = new Date(iso);
    if (isNaN(date.getTime())) {
      return '';
    }
    const time = date.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
    const days = Math.round((new Date().setHours(0, 0, 0, 0) - new Date(date).setHours(0, 0, 0, 0)) / 86_400_000);
    const day = days === 0 ? "aujourd'hui" : days === 1 ? 'hier' : 'le ' + date.toLocaleDateString('fr-FR');
    return `${day} à ${time}`;
  }
}
