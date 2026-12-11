import { ChangeDetectionStrategy, Component, DoCheck, OnDestroy, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { FestivalAdminService } from '../services/festival-admin.service';
import { NavService } from '../services/nav.service';
import { UndoService } from '../services/undo.service';
import { screenRefresh } from '../utils/screen-refresh';
import { DismissibleHintComponent } from '../components/dismissible-hint.component';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { MultiSelectComponent } from '../components/multi-select.component';
import { FestivalAdminCategoriesDialogComponent } from '../dialogs/festival-admin-categories-dialog.component';
import { FestivalAdminAddDialogComponent } from '../dialogs/festival-admin-add-dialog.component';
import { FestivalAdminDetailDialogComponent } from '../dialogs/festival-admin-detail-dialog.component';

/**
 * Fête patronale › Administratif : copie de l'écran Ressources › Administratif (AdminTabComponent) sur les fiches de
 * la fête (FestivalAdminService) — cartes, recherche, tri, filtre par catégorie (puces sur ordinateur, liste sur
 * smartphone), filtre « Administrateur » à choix multiple (le même que Ressources › Administratif), « Nouvelle
 * entrée », « Catégories… » (bureau), fiche avec flèches et verrou ; bouton « Ouvrir la comptabilité » pour qui y a
 * accès. Ses fenêtres sont dans son gabarit (chargées à la demande avec lui). Chargé par
 * `@defer` : il remet lui-même ses filtres à zéro à l'arrivée et relit la liste à l'actualisation de l'écran, après
 * une annulation et au changement de compte. Posé sur <section class="panel" app-festival-admin-tab>.
 */
@Component({
  selector: 'section[app-festival-admin-tab]',
  standalone: true,
  imports: [CommonModule, FormsModule, DismissibleHintComponent, IconComponent, PersonComponent, MultiSelectComponent,
    FestivalAdminCategoriesDialogComponent, FestivalAdminAddDialogComponent, FestivalAdminDetailDialogComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './festival-admin-tab.component.html'
})
export class FestivalAdminTabComponent implements DoCheck, OnDestroy {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly nav = inject(NavService);
  protected readonly fadmin = inject(FestivalAdminService);
  /** Compte et rôle affichés : la liste se relit quand ils changent */
  private profile?: string;

  constructor() {
    this.fadmin.active = true;
    this.fadmin.resetFilters();
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => this.fadmin.load());
    inject(UndoService).undone.pipe(takeUntilDestroyed()).subscribe(() => this.fadmin.load());
  }

  ngDoCheck(): void {
    const me = this.state.me;
    const profile = me && !this.state.accountLeft
      ? JSON.stringify([me.username, me.viewAsUser, this.state.isBureau, this.state.isAdmin]) : undefined;
    if (profile === this.profile) return;
    this.profile = profile;
    if (!profile) return;
    // Autre compte ou autre vue que lors de la dernière lecture : rien ne reste de la précédente (mots de passe compris)
    if (this.fadmin.profile !== undefined && this.fadmin.profile !== profile) this.fadmin.reset();
    this.fadmin.profile = profile;
    this.fadmin.load();
  }

  /**
   * Écran quitté : la fiche ouverte est fermée (son verrou libéré), les fenêtres aussi, et la liste oubliée — les mots
   * de passe lus pour le bureau ne restent pas en mémoire après un changement de compte ; l'arrivée suivante relit tout.
   */
  ngOnDestroy(): void {
    this.fadmin.active = false;
    this.fadmin.reset();
  }

  protected readonly trackById = (_: number, item: { id?: number }) => item.id;
}
