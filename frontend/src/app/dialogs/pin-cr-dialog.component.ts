import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { CrService } from '../services/cr.service';
import { IconComponent } from '../components/icon.component';

/**
 * Fenêtre « Épingler » d'un compte rendu (bureau, onglet CR) : le compte rendu épinglé vient en tête de la liste et en
 * haut de l'Accueil de chacun, à la place de celui qui l'était ; la case « Prévenir les membres », cochée à chaque
 * ouverture, envoie la notification du téléphone et l'annonce de la cloche (CrService.confirmPin,
 * PUT /api/cr-links/{id}/pin). Posé sur <div class="modal-backdrop" app-pin-cr-dialog> ; le bouton retour du téléphone
 * la ferme par son « ✕ » (.modal-close).
 */
@Component({
  selector: 'div[app-pin-cr-dialog]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './pin-cr-dialog.component.html'
})
export class PinCrDialogComponent {
  protected readonly cr = inject(CrService);
}
