import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { PollsService } from '../services/polls.service';
import { NavService } from '../services/nav.service';
import { IconComponent } from '../components/icon.component';
import { DateInputComponent } from '../components/date-input.component';

/**
 * Fenêtre « Nouveau sondage » / « Modifier le sondage » : ouverte depuis l'onglet Sondages et depuis la messagerie
 * (« Sondage » du trombone : le sondage publié est alors envoyé dans la conversation). État : PollsService.
 * Posé sur <div class="modal-backdrop" app-poll-edit-dialog> ; un clic sur le fond ferme la fenêtre.
 */
@Component({
  selector: 'div[app-poll-edit-dialog]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, DateInputComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './poll-edit-dialog.component.html'
})
export class PollEditDialogComponent {
  protected readonly polls = inject(PollsService);
  protected readonly nav = inject(NavService);
}
