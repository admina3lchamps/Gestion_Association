import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Subject, debounceTime } from 'rxjs';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { OwnChange } from '../models/planning.models';
import { dataWritten } from '../utils/item-writes';

/**
 * Bouton « Annuler » de la barre du haut (injecté sous le nom `undo`) : chacun annule ses propres actions des
 * 24 dernières heures, la dernière d'abord, puis la précédente à l'appui suivant.
 *  - `last` : ma dernière action encore annulable (GET /api/my-changes/last), relue après chaque écriture réussie,
 *    en changeant d'écran et au retour au premier plan ; sans elle, le bouton n'est pas affiché ;
 *  - `undo()` : confirmation qui nomme l'action, puis POST /api/my-changes/{id}/undo ; le serveur refuse l'action d'un
 *    autre, une action trop ancienne ou des données modifiées depuis (rien n'est jamais forcé). Bouton actionné
 *    aussitôt après une écriture (avant que `last` soit relu) : l'action est relue d'abord — la confirmation ne
 *    propose jamais l'action d'avant à la place de celle qui vient d'être faite ;
 *  - `undone` : émis après une annulation, pour que la coquille relise les données affichées.
 * Ce que l'Historique ne suit pas ne s'annule pas ici (messagerie, photos, réglages, préférences).
 */
@Injectable({ providedIn: 'root' })
export class UndoService {
  /** Ma dernière action encore annulable ; null : rien à annuler. */
  last: OwnChange | null = null;
  /** Annulation en cours (bouton inactif) */
  busy = false;
  /** Une annulation vient de réussir : données à relire */
  readonly undone = new Subject<void>();

  private requested = 0;
  /** Une écriture vient de réussir : `last` n'est peut-être plus ma dernière action, tant qu'elle n'a pas été relue */
  private stale = false;
  /** Le bouton a été actionné avant cette relecture : l'annulation est proposée dès sa réponse */
  private wanted = false;

  constructor(private api: PlanningApiService, private state: AppStateService) {
    dataWritten.subscribe(() => {
      this.stale = true;
    });
    dataWritten.pipe(debounceTime(500)).subscribe(() => this.refresh());
  }

  /** Bouton affiché : une action à annuler, hors lecture seule et hors « Vue comme une personne ». */
  get available(): boolean {
    return !!this.last && !!this.state.me && !this.state.me.viewAsUser && !this.state.readOnlyView && !this.state.readOnlyBlocked;
  }

  /** Relit ma dernière action annulable ; seule la dernière réponse s'applique. */
  refresh(): void {
    const request = ++this.requested;
    if (!this.state.me || this.state.me.viewAsUser) {
      this.last = null;
      this.stale = false;
      this.wanted = false;
      return;
    }
    this.api.getLastOwnChange().subscribe({
      next: (change) => {
        if (request !== this.requested) {
          return;
        }
        this.last = change ?? null;
        this.stale = false;
        if (this.wanted) {
          this.wanted = false;
          this.undo();
        }
      },
      error: (e: HttpErrorResponse) => {
        if (request === this.requested && this.wanted) {
          // Le bouton attendait cette relecture : dire pourquoi rien ne se passe
          this.wanted = false;
          this.state.onWriteError(e);
        }
      }
    });
  }

  /** Annule ma dernière action, après confirmation. */
  undo(): void {
    if (this.busy) {
      return;
    }
    if (this.stale) {
      // Une écriture vient de réussir : ma dernière action est relue avant d'être proposée (sinon la confirmation
      // nommerait l'action d'avant, et c'est elle qui serait annulée)
      this.wanted = true;
      this.refresh();
      return;
    }
    const change = this.last;
    if (!change) {
      return;
    }
    if (!window.confirm(`Annuler votre dernière action ?\n\n« ${change.label} »\n${UndoService.when(change.createdAt)}`)) {
      return;
    }
    this.busy = true;
    const request = ++this.requested;
    this.api.undoOwnChange(change.id).subscribe({
      next: (result) => {
        this.busy = false;
        if (request === this.requested) {
          // La réponse porte l'action suivante, lue après l'annulation : elle est à jour
          this.last = result.next ?? null;
          this.stale = false;
        }
        this.state.showToast(`Action annulée : ${change.label}`);
        this.undone.next();
      },
      error: (e: HttpErrorResponse) => {
        this.busy = false;
        if (e.status === 409 || e.status === 404) {
          this.state.showToast(e.error?.message ?? 'Cette action ne peut plus être annulée.');
        } else {
          this.state.onWriteError(e);
        }
        this.refresh();
      }
    });
  }

  /** « aujourd'hui à 14:05 », « hier à 18:30 », sinon la date. */
  private static when(iso: string): string {
    const date = new Date(iso);
    if (isNaN(date.getTime())) {
      return '';
    }
    const time = date.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
    const days = Math.round((new Date().setHours(0, 0, 0, 0) - new Date(date).setHours(0, 0, 0, 0)) / 86_400_000);
    const day = days === 0 ? "aujourd'hui" : days === 1 ? 'hier' : 'le ' + date.toLocaleDateString('fr-FR');
    return `${day} à ${time}`;
  }
}
