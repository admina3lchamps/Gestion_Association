import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { MessagesService } from '../services/messages.service';
import { IconComponent } from '../components/icon.component';
import { ActiveMessage } from '../models/planning.models';

/**
 * Fenêtre d'un message du bureau à l'ouverture de l'application (un message à la fois, case « Ne plus afficher ») :
 * MessagesService.popupMessage / closePopup. Posé sur <div class="modal-backdrop message-backdrop" app-popup-message-dialog>.
 */
@Component({
  selector: 'div[app-popup-message-dialog]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './popup-message-dialog.component.html'
})
export class PopupMessageDialogComponent {
  protected readonly messages = inject(MessagesService);

  /** Message affiché (la fenêtre n'existe que s'il y en a un) */
  protected get pm(): ActiveMessage {
    return this.messages.popupMessage!;
  }
}
