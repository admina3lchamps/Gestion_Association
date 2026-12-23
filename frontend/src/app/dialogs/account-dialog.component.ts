import { Component, EventEmitter, Output, inject, ChangeDetectionStrategy } from '@angular/core';
import { AvatarsService } from '../services/avatars.service';
import { CommonModule } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from '../services/planning-api.service';
import { AppStateService } from '../services/app-state.service';
import { IconComponent } from '../components/icon.component';
import { AvatarCropperComponent } from '../components/avatar-cropper.component';
import { CurrentUser } from '../models/planning.models';

/**
 * Fenêtre « Mon compte » (menu du compte) : image du compte (AvatarCropperComponent, PUT/DELETE /api/me/avatar),
 * nom, rôle, dernière connexion et adresse e-mail personnelle. Sortie : closed.
 */
@Component({
  selector: 'div[app-account-dialog]',
  standalone: true,
  imports: [CommonModule, IconComponent, AvatarCropperComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './account-dialog.component.html'
})
export class AccountDialogComponent {
  protected readonly state = inject(AppStateService);

  /** Utilisateur connecté (la fenêtre ne s'ouvre qu'une fois connu) */
  protected get me(): CurrentUser {
    return this.state.me!;
  }

  protected readonly usernameParts = this.me.username.split(/(?<=[@.])/);

  /** Fermeture de la fenêtre */
  @Output() readonly closed = new EventEmitter<void>();

  private readonly api = inject(PlanningApiService);
  private readonly avatars = inject(AvatarsService);

  /** Image recadrée (AvatarCropperComponent) : PUT /api/me/avatar, ou DELETE si l'image est retirée (null). */
  onAvatarCropped(image: string | null): void {
    const request = image ? this.api.setAvatar(image) : this.api.removeAvatar();
    request.subscribe({
      next: (p) => {
        this.state.profile = p;
        this.avatars.load();
        this.state.showToast(image ? 'Image enregistrée' : 'Image retirée : initiales affichées');
      },
      error: (e: HttpErrorResponse) => this.state.showToast(e.error?.message ?? "Erreur lors de l'enregistrement de l'image")
    });
  }
}
