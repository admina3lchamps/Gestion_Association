import { IconComponent } from './icon.component';
import { Component, EventEmitter, Input, Output, ChangeDetectionStrategy } from '@angular/core';
import { PersonComponent } from './person.component';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { CommentTarget, ItemComment } from '../models/planning.models';
import { PlanningApiService } from '../services/planning-api.service';
import { AutoGrowDirective } from './auto-grow.directive';

/**
 * Commentaires d'un élément (tâche, « À faire », entrée administrative), enregistrés immédiatement :
 * ajout, modification et suppression (auteur, bureau et administrateurs), avec auteur et dates.
 */
@Component({
  selector: 'app-comments',
  standalone: true,
  imports: [IconComponent, PersonComponent, CommonModule, FormsModule, AutoGrowDirective],
  template: `
    <div class="cm">
      <div class="cm-head">Commentaires <span class="cm-count" *ngIf="comments.length > 0">({{ comments.length }})</span></div>
      <div class="cm-new" *ngIf="canAdd">
        <textarea appAutoGrow rows="2" [(ngModel)]="draft" [maxlength]="maxLength" placeholder="Ajouter un commentaire…"
                  aria-label="Nouveau commentaire" [disabled]="busy"></textarea>
        <button type="button" class="cm-btn cm-primary" (click)="add()" [disabled]="busy || !draft.trim()">Ajouter</button>
      </div>
      <p class="cm-empty" *ngIf="comments.length === 0">Aucun commentaire.</p>
      <div class="cm-item" *ngFor="let c of comments; trackBy: trackById">
        <ng-container *ngIf="editingId !== c.id; else editTpl">
          <div class="cm-body">{{ c.body }}</div>
          <div class="cm-meta">
            <span><app-person *ngIf="c.createdBy; else unknownAuthor" [name]="c.createdBy" [account]="c.createdByKey" [inline]="true"></app-person><ng-template #unknownAuthor>Auteur inconnu</ng-template> · {{ c.createdAt | date:'dd/MM/yyyy HH:mm' }}</span>
            <span *ngIf="c.updatedAt" class="cm-updated">· modifié par {{ c.updatedBy }} le {{ c.updatedAt | date:'dd/MM/yyyy HH:mm' }}</span>
            <span class="cm-actions" *ngIf="canAdd && c.editable">
              <button type="button" class="cm-link" (click)="startEdit(c)" [disabled]="busy"><app-icon class="sm" name="edit"></app-icon> Modifier</button>
              <button type="button" class="cm-link cm-danger" (click)="remove(c)" [disabled]="busy"><app-icon class="sm" name="trash"></app-icon> Supprimer</button>
            </span>
          </div>
        </ng-container>
        <ng-template #editTpl>
          <textarea appAutoGrow rows="3" [(ngModel)]="editText" [maxlength]="maxLength" aria-label="Modifier le commentaire" [disabled]="busy"></textarea>
          <div class="cm-edit-actions">
            <span class="cm-chars">{{ editText.length }} / {{ maxLength }}</span>
            <button type="button" class="cm-btn" (click)="editingId = undefined" [disabled]="busy">Annuler</button>
            <button type="button" class="cm-btn cm-primary" (click)="saveEdit(c)" [disabled]="busy || !editText.trim()">Enregistrer</button>
          </div>
        </ng-template>
      </div>
    </div>
  `,
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [`
    .cm { margin-top: 0.4rem; }
    .cm-head { font-weight: 600; font-size: 0.85rem; margin-bottom: 0.3rem; }
    .cm-count { color: var(--muted); font-weight: 500; }
    .cm-new { display: flex; gap: 0.4rem; align-items: flex-end; margin-bottom: 0.4rem; }
    textarea { flex: 1; width: 100%; box-sizing: border-box; padding: 0.35rem 0.5rem; border: 1px solid var(--border);
               border-radius: 6px; font: inherit; font-size: 0.88rem; resize: vertical; background: var(--surface); color: inherit; }
    .cm-empty { margin: 0.2rem 0; color: var(--muted); font-size: 0.82rem; }
    .cm-item { border: 1px solid var(--border); border-left: 4px solid var(--danger); background: var(--surface-2); border-radius: 6px; padding: 0.45rem 0.6rem; margin-bottom: 0.5rem; }
    .cm-body { white-space: pre-wrap; font-size: 0.88rem; overflow-wrap: anywhere; }
    .cm-meta { display: flex; flex-wrap: wrap; gap: 0.2rem 0.4rem; align-items: center; margin-top: 0.2rem;
               font-size: 0.74rem; color: var(--muted); }
    .cm-actions { margin-left: auto; display: inline-flex; gap: 0.3rem; }
    .cm-link { border: none; background: transparent; cursor: pointer; padding: 0.05rem 0.2rem; font: inherit; color: var(--primary); }
    .cm-danger { color: var(--danger); }
    .cm-btn { border: 1px solid var(--border); background: var(--surface); border-radius: 6px; padding: 0.3rem 0.6rem; cursor: pointer;
              font: inherit; font-size: 0.8rem; font-weight: 600; color: inherit; white-space: nowrap; }
    .cm-primary { background: var(--primary); border-color: var(--primary); color: var(--on-primary); }
    .cm-btn:disabled, .cm-link:disabled { opacity: 0.5; cursor: not-allowed; }
    .cm-edit-actions { display: flex; gap: 0.4rem; justify-content: flex-end; align-items: center; margin-top: 0.3rem; }
    .cm-chars { margin-right: auto; font-size: 0.74rem; color: var(--muted); }
    @media (max-width: 768px) { textarea { font-size: 16px; } }
  `]
})
export class CommentsComponent {
  /** Type et identifiant de l'élément commenté (POST /api/comments) */
  @Input({ required: true }) targetType!: CommentTarget;
  @Input({ required: true }) targetId!: number;
  /** Commentaires actuels, du plus récent au plus ancien */
  @Input() comments: ItemComment[] = [];
  /** Droit de commenter l'élément (et de modifier ses propres commentaires) */
  @Input() canAdd = false;
  /** Longueur maximale d'un commentaire (identique au serveur) */
  @Input() maxLength = 4000;
  /** Liste à jour après un ajout, une modification ou une suppression */
  @Output() commentsChange = new EventEmitter<ItemComment[]>();
  /** Erreur du serveur : le message est affiché par le parent (DetailService.onCommentError) */
  @Output() failed = new EventEmitter<HttpErrorResponse>();

  draft = '';
  editingId?: number;
  editText = '';
  busy = false;

  constructor(private api: PlanningApiService) {}

  trackById(_: number, c: ItemComment): number {
    return c.id;
  }

  add(): void {
    const body = this.draft.trim();
    if (!body) {
      return;
    }
    this.run(this.api.addComment(this.targetType, this.targetId, body), () => (this.draft = ''));
  }

  startEdit(c: ItemComment): void {
    this.editingId = c.id;
    this.editText = c.body;
  }

  saveEdit(c: ItemComment): void {
    this.run(this.api.updateComment(c.id, this.editText.trim()), () => (this.editingId = undefined));
  }

  remove(c: ItemComment): void {
    const preview = c.body.length > 80 ? c.body.substring(0, 80) + '…' : c.body;
    if (window.confirm(`Supprimer ce commentaire ?\n\n« ${preview} »`)) {
      this.run(this.api.deleteComment(c.id), () => undefined);
    }
  }

  private run(request: import('rxjs').Observable<ItemComment[]>, done: () => void): void {
    this.busy = true;
    request.subscribe({
      next: (list) => {
        this.busy = false;
        done();
        this.comments = list;
        this.commentsChange.emit(list);
      },
      error: (e: HttpErrorResponse) => {
        this.busy = false;
        this.failed.emit(e);
      }
    });
  }
}
