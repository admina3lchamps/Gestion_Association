import { Component, EventEmitter, Output, inject, ChangeDetectionStrategy } from '@angular/core';
import { AppStateService } from '../services/app-state.service';
import { IconComponent } from '../components/icon.component';
import { androidAppVersion } from '../utils/android';

/**
 * Fenêtre « À propos » (menu du compte) : nom de l'association et année de création (AppStateService.org), version de l'application et environnement (GET /api/version, lus au
 * démarrage par AppStateService.loadVersion) et informations sur les données personnelles. Sortie : closed.
 * Licence : l'application est un logiciel libre (AGPL-3.0) ; le lien « Code source » (AppStateService.sourceUrl, lu avec
 * la version) propose le code à chaque utilisateur, comme l'exige l'article 13 de cette licence : ne pas le retirer du
 * code. Une association peut le masquer par un réglage du serveur (ORG_SOURCE_LINK=false, permis à qui met en service
 * l'application sans la modifier ou propose le code de sa version par un autre moyen) : sourceUrl reste alors vide.
 */
@Component({
  selector: 'div[app-about-dialog]',
  standalone: true,
  imports: [IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './about-dialog.component.html'
})
export class AboutDialogComponent {
  /** Version de l'application Android installée (lue dans l'agent utilisateur de sa WebView), sinon vide */
  protected readonly androidVersion = androidAppVersion();
  protected readonly state = inject(AppStateService);
  /** Année en cours */
  protected readonly currentYear = new Date().getFullYear();

  /** Fermeture de la fenêtre */
  @Output() readonly closed = new EventEmitter<void>();

  constructor() {
    // Lecture échouée au démarrage (réseau) : nouvel essai à l'ouverture de la fenêtre
    if (!this.state.appVersion) {
      this.state.loadVersion();
    }
  }
}
