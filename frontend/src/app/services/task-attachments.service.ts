import { Injectable, inject } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { TaskAttachment } from '../models/planning.models';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { shrinkReceipt } from '../utils/receipt-image';
import { MAX_ATTACHMENT_BYTES, MAX_ATTACHMENTS, isImageType } from '../utils/attachment-types';
import { downloadBlob } from '../utils/csv';
import { saveAndroidBlob } from '../utils/android';
import { NBSP } from '../utils/typography';

/** Fichier choisi, prêt à l'envoi (photo déjà réduite). */
interface PendingFile {
  name: string;
  blob: Blob;
}

/**
 * Pièces jointes de la tâche ouverte dans la fiche (`TaskAttachmentsComponent`) : liste relue à l'ouverture, envoi un
 * fichier après l'autre (une photo est d'abord réduite), retrait après confirmation, lecture d'un fichier — une photo
 * s'affiche en grand dans la fenêtre `AttachmentViewerDialogComponent`, posée par la coquille au-dessus de la fiche
 * (une fenêtre dans la fiche serait floutée avec elle) ; un PDF ou un document s'enregistre sur l'appareil. Le fichier
 * est toujours lu par l'application, jamais ouvert par une adresse. Les droits sont vérifiés par le serveur.
 * Chaque liste relue (ouverture, ajout, retrait) met à jour le compteur de la tâche dans les listes (`attachmentCount`).
 */
@Injectable({ providedIn: 'root' })
export class TaskAttachmentsService {
  private readonly api = inject(PlanningApiService);
  private readonly state = inject(AppStateService);

  /** Tâche dont la liste est affichée. */
  taskId?: number;
  attachments: TaskAttachment[] = [];
  /** Le stockage est configuré : on peut ajouter des fichiers. */
  enabled = false;
  loading = false;
  pending: PendingFile[] = [];
  sending?: PendingFile;
  /** Pièce jointe en cours de lecture ou de retrait. */
  busyId?: number;
  /** Photo affichée en grand (adresse `blob:` libérée à la fermeture). */
  viewer?: { attachment: TaskAttachment; url: string; blob: Blob };
  /** Change à chaque tâche ouverte ou fermée : une réponse d'une visite passée ne touche à rien. */
  private visit = 0;

  /** Encore de la place pour un fichier sur la tâche (cinq au plus). */
  get room(): number {
    return MAX_ATTACHMENTS - this.attachments.length - this.pending.length;
  }

  isImage(a: TaskAttachment): boolean {
    return isImageType(a.contentType);
  }

  /** Fiche ouverte sur une tâche : sa liste est relue. */
  open(taskId: number): void {
    if (taskId === this.taskId) {
      return;
    }
    this.reset();
    this.taskId = taskId;
    this.loading = true;
    const visit = this.visit;
    this.api.taskAttachments(taskId).subscribe({
      next: (list) => {
        if (visit === this.visit) {
          this.loading = false;
          this.apply(list.enabled, list.attachments);
          this.syncCount(taskId, list.attachments.length);
        }
      },
      error: (e: HttpErrorResponse) => {
        if (visit === this.visit) {
          this.loading = false;
          this.state.onReadError(e);
        }
      }
    });
  }

  /** Fiche fermée (ou passée à une autre ligne) : rien ne reste, la photo affichée est libérée. */
  leave(taskId: number | undefined): void {
    if (taskId === this.taskId) {
      this.reset();
    }
  }

  /** Fichiers choisis (appareil photo, galerie, fichiers) : une photo est réduite, puis tout part l'un après l'autre. */
  async add(input: HTMLInputElement): Promise<void> {
    const files = Array.from(input.files ?? []);
    input.value = '';
    const taskId = this.taskId;
    if (taskId == null || !this.enabled) {
      return;
    }
    const visit = this.visit;
    for (const file of files) {
      if (this.room <= 0) {
        this.state.showToast(`Une tâche porte ${MAX_ATTACHMENTS} pièces jointes au plus`);
        break;
      }
      const ready = await shrinkReceipt(file);
      if (visit !== this.visit) {
        // Fiche fermée pendant la réduction de la photo : le fichier n'est joint à rien
        return;
      }
      if (ready.blob.size > MAX_ATTACHMENT_BYTES) {
        this.state.showToast(`« ${file.name} » dépasse 10${NBSP}Mo : il n'a pas été ajouté`);
        continue;
      }
      this.pending = [...this.pending, ready];
    }
    this.sendNext(taskId);
  }

  remove(a: TaskAttachment): void {
    const taskId = this.taskId;
    if (taskId == null || this.busyId != null
      || !window.confirm(`Retirer « ${a.name} » de la tâche ?\n\nLe fichier reste dans le dossier des tâches de SharePoint.`)) {
      return;
    }
    const visit = this.visit;
    this.busyId = a.id;
    this.api.removeTaskAttachment(taskId, a.id).subscribe({
      next: (list) => {
        this.syncCount(taskId, list.attachments.length);
        if (visit === this.visit) {
          this.busyId = undefined;
          this.apply(list.enabled, list.attachments);
          this.state.showToast('Pièce jointe retirée');
        }
      },
      error: (e: HttpErrorResponse) => {
        if (visit === this.visit) {
          this.busyId = undefined;
          this.state.onWriteError(e);
        }
      }
    });
  }

  /** Affiche une photo en grand, ou enregistre un PDF ou un document sur l'appareil. */
  openAttachment(a: TaskAttachment): void {
    const taskId = this.taskId;
    if (taskId == null || this.busyId != null) {
      return;
    }
    const visit = this.visit;
    this.busyId = a.id;
    this.api.getTaskAttachment(taskId, a.id).subscribe({
      next: (blob) => {
        if (visit !== this.visit) {
          return;
        }
        this.busyId = undefined;
        if (this.isImage(a)) {
          this.closeViewer();
          this.viewer = { attachment: a, url: URL.createObjectURL(blob), blob };
        } else {
          this.save(a.name, blob);
        }
      },
      error: (e: HttpErrorResponse) => {
        if (visit === this.visit) {
          this.busyId = undefined;
          this.tellFileError(e, e.status === 404 ? 'Ce fichier est introuvable dans SharePoint'
            : 'Le fichier n\'a pas pu être lu : réessayez dans un instant');
        }
      }
    });
  }

  downloadViewed(): void {
    if (this.viewer) {
      this.save(this.viewer.attachment.name, this.viewer.blob);
    }
  }

  closeViewer(): void {
    if (this.viewer) {
      URL.revokeObjectURL(this.viewer.url);
      this.viewer = undefined;
    }
  }

  private sendNext(taskId: number): void {
    const next = this.pending[0];
    if (this.sending || !next) {
      return;
    }
    const visit = this.visit;
    this.sending = next;
    this.api.addTaskAttachment(taskId, next.blob, next.name).subscribe({
      next: (list) => {
        this.syncCount(taskId, list.attachments.length);
        if (visit !== this.visit) {
          return;
        }
        this.sending = undefined;
        this.pending = this.pending.filter((p) => p !== next);
        this.apply(list.enabled, list.attachments);
        if (this.pending.length > 0) {
          this.sendNext(taskId);
        } else {
          this.state.showToast('Pièce jointe ajoutée');
        }
      },
      error: (e: HttpErrorResponse) => {
        if (visit !== this.visit) {
          return;
        }
        // Fichier refusé (type, taille, saison terminée…) : le message du serveur est dit, les suivants partent
        this.sending = undefined;
        this.pending = this.pending.filter((p) => p !== next);
        this.state.onWriteError(e);
        if (e.status !== 0 && e.status !== 401) {
          this.sendNext(taskId);
        } else {
          this.pending = [];
        }
      }
    });
  }

  /**
   * Compteur de la tâche dans les listes (Planning, À venir) recalé sur la liste du serveur — même si la fiche a été
   * fermée pendant l'envoi : la réponse décrit toujours cette tâche.
   */
  private syncCount(taskId: number, count: number): void {
    const task = this.state.dashboard?.tasks.find((t) => t.id === taskId);
    if (task) {
      task.attachmentCount = count;
    }
  }

  /** Liste relue : nouvelle référence seulement si elle a changé (liste *ngFor stable). */
  private apply(enabled: boolean, attachments: TaskAttachment[]): void {
    this.enabled = enabled;
    const same = attachments.length === this.attachments.length
      && attachments.every((a, i) => a.id === this.attachments[i].id && a.name === this.attachments[i].name);
    if (!same) {
      this.attachments = attachments;
    }
  }

  private reset(): void {
    this.visit++;
    this.closeViewer();
    this.taskId = undefined;
    this.attachments = [];
    this.enabled = false;
    this.loading = false;
    this.pending = [];
    this.sending = undefined;
    this.busyId = undefined;
  }

  private save(name: string, blob: Blob): void {
    const visit = this.visit;
    const androidSave = saveAndroidBlob(name, blob, () => visit === this.visit);
    if (!androidSave) {
      downloadBlob(name, blob);
      return;
    }
    androidSave.catch(() => {
      if (visit === this.visit) {
        this.state.showToast('Le fichier n’a pas pu être téléchargé : réessayez dans un instant', AppStateService.ERROR_TOAST_MS);
      }
    });
  }

  /** Échec de la lecture d'un fichier : le message du serveur arrive lui aussi en fichier ; il est lu avant d'être dit. */
  private tellFileError(e: HttpErrorResponse, fallback: string): void {
    const tell = (message: string): void => this.state.showToast(message || fallback, AppStateService.ERROR_TOAST_MS);
    if (e.status === 401) {
      return;
    }
    if (e.status === 0) {
      tell('Pas de connexion internet');
    } else if (e.error instanceof Blob) {
      e.error.text().then((text) => {
        let body: unknown;
        try {
          body = JSON.parse(text);
        } catch {
          body = undefined;
        }
        tell(this.state.serverMessage(new HttpErrorResponse({ error: body, status: e.status })));
      }, () => tell(''));
    } else {
      tell(this.state.serverMessage(e));
    }
  }
}
