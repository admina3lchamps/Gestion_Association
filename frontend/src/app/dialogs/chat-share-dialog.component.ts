import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ChatConversation } from '../models/planning.models';
import { ChatService } from '../services/chat.service';
import { IconComponent } from '../components/icon.component';
import { hueOf } from '../components/person.component';
import { initialsOf } from '../utils/text';

/**
 * Fenêtre « Partager dans la messagerie » : choix de la conversation qui reçoit un sondage, un message du bureau ou des
 * photos de la galerie (ChatService.openShare et openSharePhotos, depuis Sondages, Messages et Photos). Posé sur <div class="modal-backdrop" app-chat-share-dialog>.
 */
@Component({
  selector: 'div[app-chat-share-dialog]',
  host: { class: 'modal-backdrop', '(click)': 'chat.share = undefined' },
  standalone: true,
  imports: [CommonModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div class="modal-card chat-dialog" *ngIf="chat.share as share" (click)="$event.stopPropagation()" role="dialog" aria-modal="true"
         aria-label="Partager dans la messagerie">
      <button type="button" class="modal-close" (click)="chat.share = undefined" title="Fermer" aria-label="Fermer"><app-icon class="sm" name="x"></app-icon></button>
      <h3>Partager dans la messagerie</h3>
      <p class="hint">{{ share.kind === 'POLL' ? 'Sondage' : share.kind === 'PHOTOS' ? 'Galerie' : 'Message du bureau' }} : <b>{{ share.title }}</b></p>
      <div class="chat-people">
        <button type="button" class="chat-person" *ngFor="let c of chat.conversations; trackBy: trackById" (click)="chat.shareTo(c)">
          <span class="avatar sm" [class.general]="c.kind === 'GENERAL'" [style.--h]="hue(c.title)" aria-hidden="true">
            <app-icon class="sm" *ngIf="c.kind !== 'DIRECT'; else initialsTpl" name="users"></app-icon>
            <ng-template #initialsTpl>{{ initials(c.title) }}</ng-template>
          </span>
          <span>{{ c.title }}</span>
        </button>
        <p class="chat-none" *ngIf="chat.conversations.length === 0">{{ chat.loaded ? 'Aucune conversation.' : 'Chargement…' }}</p>
      </div>
      <div class="modal-actions">
        <button type="button" class="btn" (click)="chat.share = undefined">Annuler</button>
      </div>
    </div>`
})
export class ChatShareDialogComponent {
  protected readonly chat = inject(ChatService);

  trackById(_: number, c: ChatConversation): number {
    return c.id;
  }

  initials(name: string): string {
    return initialsOf(name);
  }

  hue(name: string): number {
    return hueOf(name);
  }
}
