import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { TaskAttachmentsService } from '../services/task-attachments.service';
import { IconComponent } from '../components/icon.component';

/**
 * Photo jointe à une tâche, affichée en grand au-dessus de la fiche de la tâche. Posé par la coquille sur
 * <div class="modal-backdrop" app-attachment-viewer-dialog>, juste après la fiche : une fenêtre posée dans la fiche serait
 * floutée et figée avec elle (`overlay-under`). L'image n'existe que par une adresse `blob:`, libérée à la fermeture.
 */
@Component({
  selector: 'div[app-attachment-viewer-dialog]',
  standalone: true,
  imports: [CommonModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div class="modal-card detail-card acc-viewer" *ngIf="files.viewer as v" (click)="$event.stopPropagation()" role="dialog"
         aria-modal="true" [attr.aria-label]="'Pièce jointe ' + v.attachment.name">
      <button type="button" class="modal-close" (click)="files.closeViewer()" title="Fermer" aria-label="Fermer"><app-icon class="sm" name="x"></app-icon></button>
      <h3><app-icon class="win-icon" name="image"></app-icon> {{ v.attachment.name }}</h3>
      <div class="acc-viewer-frame" tabindex="0" role="group" aria-label="Image jointe à la tâche">
        <img [src]="v.url" [alt]="v.attachment.name" />
      </div>
      <div class="modal-actions">
        <button type="button" class="btn btn-outline-dark" (click)="files.downloadViewed()">
          <app-icon class="sm" name="download"></app-icon> Télécharger</button>
        <button type="button" class="btn btn-outline" (click)="files.closeViewer()">Fermer</button>
      </div>
    </div>
  `
})
export class AttachmentViewerDialogComponent {
  protected readonly files = inject(TaskAttachmentsService);
}
