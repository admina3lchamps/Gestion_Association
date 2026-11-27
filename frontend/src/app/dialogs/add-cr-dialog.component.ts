import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { CrService } from '../services/cr.service';
import { IconComponent } from '../components/icon.component';
import { DateInputComponent } from '../components/date-input.component';
import { SharePointBrowserComponent } from '../components/sharepoint-browser.component';

/**
 * Fenêtre « Nouveau compte rendu » (bureau, onglet CR) : titre, date et document — fichier choisi dans SharePoint ou
 * envoyé depuis l'appareil, ou lien saisi si SharePoint n'est pas configuré (CrService.addCrLink, POST /api/cr-links).
 * Posé sur <div class="modal-backdrop" app-add-cr-dialog>.
 */
@Component({
  selector: 'div[app-add-cr-dialog]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, DateInputComponent, SharePointBrowserComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './add-cr-dialog.component.html'
})
export class AddCrDialogComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly cr = inject(CrService);
}
