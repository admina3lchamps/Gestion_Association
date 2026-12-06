import { Component, DestroyRef, OnInit, inject, ChangeDetectionStrategy } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from '../services/planning-api.service';
import { AppStateService } from '../services/app-state.service';
import { NavService } from '../services/nav.service';
import { IconComponent } from '../components/icon.component';
import { AccountingExportStatus } from '../models/planning.models';
import { KeepUnitsPipe } from '../components/keep-units.pipe';
import { screenRefresh } from '../utils/screen-refresh';

/**
 * Administration › Sauvegarde, carte « Export de la comptabilité dans SharePoint » (administrateurs seulement ; le
 * serveur refuse les autres) : chaque samedi vers 1 h, le serveur dépose de lui-même le classeur complet de la
 * comptabilité — celui de « Tout exporter » — dans le dossier réservé de SharePoint, copie de secours lisible sans
 * l'application. La carte porte l'interrupteur (réglage commun `accountingExportEnabled`), le dossier, le dernier
 * export réussi, la dernière erreur survenue depuis, et « Exporter maintenant » (le même dépôt, à la demande).
 * Chargé à la demande (`settings-menu`) : seuls les administrateurs l'ouvrent.
 */
@Component({
  selector: 'section[app-accounting-export]',
  standalone: true,
  imports: [CommonModule, IconComponent, KeepUnitsPipe],
  templateUrl: './accounting-export.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  host: { class: 'card set-card accounting-export' }
})
export class AccountingExportComponent implements OnInit {
  protected readonly state = inject(AppStateService);
  protected readonly nav = inject(NavService);
  private readonly api = inject(PlanningApiService);
  private readonly destroyRef = inject(DestroyRef);

  /** État de l'export ; absent tant qu'il n'est pas lu */
  protected status?: AccountingExportStatus;
  /** L'état n'a pas pu être lu */
  protected failed = false;
  /** « Exporter maintenant » en cours (bouton désactivé : pas de second dépôt) */
  protected busy = false;
  /** Seule la réponse de la dernière lecture s'applique ; un dépôt réussi, qui rend l'état, périme celles d'avant */
  private requested = 0;
  /** L'écran a été quitté : la réponse tardive d'un dépôt n'y relit plus rien */
  private destroyed = false;

  ngOnInit(): void {
    this.destroyRef.onDestroy(() => (this.destroyed = true));
    this.load();
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : l'état est relu, hors d'un dépôt en cours
    screenRefresh.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => {
      if (!this.busy) {
        this.load();
      }
    });
  }

  /** GET /api/backup/accounting-export. */
  private load(): void {
    if (this.destroyed) {
      return;
    }
    const request = ++this.requested;
    this.api.accountingExportStatus().pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (status) => {
        if (request === this.requested) {
          this.status = status;
          this.failed = false;
        }
      },
      error: () => {
        if (request === this.requested) {
          this.failed = true;
        }
      }
    });
  }

  /** La dernière erreur n'est montrée que si aucun export n'a réussi depuis. */
  protected get errorShown(): boolean {
    const s = this.status;
    return !!s?.lastError && !!s.lastErrorAt && (!s.lastSuccessAt || s.lastErrorAt > s.lastSuccessAt);
  }

  /** Interrupteur : réglage commun (PUT /api/settings). Refusé, il revient à sa place. */
  protected setEnabled(input: HTMLInputElement): void {
    const value = input.checked;
    this.state.saveSettings({ accountingExportEnabled: value }).subscribe({
      next: (settings) => {
        this.state.applySettings(settings);
        this.state.showToast(value ? 'Export hebdomadaire de la comptabilité activé' : 'Export hebdomadaire de la comptabilité désactivé');
      },
      error: (e: HttpErrorResponse) => {
        // Une case sans modèle ne revient pas d'elle-même à un réglage resté le même
        input.checked = this.state.accountingExportEnabled;
        this.state.onWriteError(e);
      }
    });
  }

  /** « Exporter maintenant » : même dépôt que le passage du samedi (POST /api/backup/accounting-export). */
  protected exportNow(): void {
    if (this.busy) {
      return;
    }
    this.busy = true;
    this.api.exportAccountingToSharePoint().subscribe({
      next: (status) => {
        this.busy = false;
        this.requested++;
        this.status = status;
        this.failed = false;
        this.state.showToast(`Comptabilité exportée dans SharePoint : ${status.lastFile ?? status.folder}`);
      },
      error: (e: HttpErrorResponse) => {
        this.busy = false;
        // Affiché le temps d'un message d'erreur : pour un refus (comptabilité vide, dépôt déjà en cours), le serveur
        // n'enregistre rien — ce message est la seule trace de la raison
        this.state.showToast(e.error?.message ?? 'Export de la comptabilité dans SharePoint impossible', AppStateService.ERROR_TOAST_MS);
        // Un dépôt en échec vient d'être enregistré par le serveur : l'erreur s'affiche dans la carte
        this.load();
      }
    });
  }
}
