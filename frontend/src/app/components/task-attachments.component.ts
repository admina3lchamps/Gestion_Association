import { ChangeDetectionStrategy, Component, Input, OnChanges, OnDestroy, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { TaskAttachment } from '../models/planning.models';
import { TaskAttachmentsService } from '../services/task-attachments.service';
import { IconComponent } from './icon.component';
import { ATTACHMENT_ACCEPT, ATTACHMENT_HINT } from '../utils/attachment-types';
import { formatFileSize } from '../utils/files';

/**
 * « Pièces jointes » de la fiche d'une tâche : photos, PDF et documents (cinq au plus), ouverts ou téléchargés par
 * tous ; ajout (« Ajouter une photo ou un document » : appareil photo ou galerie sur téléphone) et retrait pour qui
 * peut modifier la tâche. Même présentation que les justificatifs de la comptabilité. État : `TaskAttachmentsService`.
 */
@Component({
  selector: 'app-task-attachments',
  standalone: true,
  imports: [CommonModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div class="task-files">
      <div class="task-files-head" id="task-files-title">Pièces jointes
        <span class="task-files-count" *ngIf="files.attachments.length > 0">({{ files.attachments.length }})</span></div>
      <ul class="task-files-list" aria-labelledby="task-files-title" *ngIf="files.attachments.length > 0 || files.pending.length > 0">
        <li class="acc-line" *ngFor="let a of files.attachments; trackBy: trackById">
          <app-icon class="sm" [name]="files.isImage(a) ? 'image' : 'file'"></app-icon>
          <span class="acc-line-name">{{ a.name }}</span>
          <span class="acc-line-state">{{ size(a) }}</span>
          <button type="button" class="btn btn-outline btn-sm" [disabled]="files.busyId != null" (click)="files.openAttachment(a)"
                  [attr.aria-label]="(files.isImage(a) ? 'Voir ' : 'Télécharger ') + a.name">
            {{ files.busyId === a.id ? 'Lecture…' : files.isImage(a) ? 'Voir' : 'Télécharger' }}</button>
          <button type="button" class="btn-remove-opt" *ngIf="canEdit" [disabled]="files.busyId != null || !!files.sending"
                  (click)="files.remove(a)" title="Retirer ce fichier de la tâche" [attr.aria-label]="'Retirer la pièce jointe ' + a.name"><app-icon class="sm" name="x"></app-icon></button>
        </li>
        <li class="acc-line pending" *ngFor="let p of files.pending">
          <app-icon class="sm" name="clip"></app-icon>
          <span class="acc-line-name">{{ p.name }}</span>
          <span class="acc-line-state">{{ files.sending === p ? 'Envoi…' : 'En attente' }}</span>
        </li>
      </ul>
      <p class="hint" *ngIf="files.attachments.length === 0 && files.pending.length === 0">
        {{ files.loading ? 'Chargement…' : !canEdit ? 'Aucune pièce jointe.' : files.enabled
          ? 'Aucune pour le moment : photographiez un plan ou une affiche, ou joignez un devis, une liste…'
          : 'Le dépôt de fichiers demande SharePoint, qui n\\'est pas configuré sur ce serveur.' }}</p>
      <div class="gym-actions" *ngIf="canEdit && files.enabled">
        <button type="button" class="btn btn-outline-dark" [disabled]="!!files.sending || files.room <= 0" (click)="picker.click()"
                [title]="files.room <= 0 ? 'Une tâche porte cinq pièces jointes au plus' : hint">
          <app-icon class="sm" name="clip"></app-icon> Ajouter une photo ou un document</button>
        <input #picker type="file" hidden [accept]="accept" multiple (change)="files.add(picker)" />
      </div>
    </div>
  `
})
export class TaskAttachmentsComponent implements OnChanges, OnDestroy {
  protected readonly files = inject(TaskAttachmentsService);
  protected readonly accept = ATTACHMENT_ACCEPT;
  protected readonly hint = ATTACHMENT_HINT;

  /** Tâche affichée dans la fiche */
  @Input({ required: true }) taskId!: number;
  /** Ajout et retrait permis (saison en cours, tâche que personne d'autre ne modifie) */
  @Input() canEdit = false;

  private shown?: number;

  ngOnChanges(): void {
    if (this.shown !== this.taskId) {
      this.files.leave(this.shown);
      this.shown = this.taskId;
      this.files.open(this.taskId);
    }
  }

  ngOnDestroy(): void {
    this.files.leave(this.shown);
  }

  trackById(_: number, a: TaskAttachment): number {
    return a.id;
  }

  size(a: TaskAttachment): string {
    return formatFileSize(a.size);
  }
}
