import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MembersService } from '../services/members.service';
import { IconComponent } from '../components/icon.component';

/**
 * Fenêtre « Nouveau membre ou bénévole » (bureau, onglet Présences) : MembersService.addMember (POST /api/members).
 * Posé sur <div class="modal-backdrop" app-add-member-dialog>.
 */
@Component({
  selector: 'div[app-add-member-dialog]',
  standalone: true,
  imports: [FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './add-member-dialog.component.html'
})
export class AddMemberDialogComponent {
  protected readonly members = inject(MembersService);
}
