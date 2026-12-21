import { Component, DestroyRef, OnInit, inject, ChangeDetectionStrategy } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from '../services/planning-api.service';
import { AppStateService } from '../services/app-state.service';
import { NavService } from '../services/nav.service';
import { IconComponent } from '../components/icon.component';
import { AccountingExportFrequency, AccountingExportStatus } from '../models/planning.models';
import { KeepUnitsPipe } from '../components/keep-units.pipe';
import { screenRefresh } from '../utils/screen-refresh';

/** Fréquences proposées : ce que le serveur fait de chacune est dans `ExportFrequency.java` (jours, classeurs gardés). */
const FREQUENCIES: { value: AccountingExportFrequency; label: string; rhythm: string; keep: number }[] = [
  { value: 'DAILY', label: 'Chaque jour', rhythm: 'un classeur par jour', keep: 30 },
  { value: 'WEEKLY', label: 'Chaque semaine (le samedi)', rhythm: 'un classeur par semaine, le samedi', keep: 12 },
  { value: 'MONTHLY', label: 'Chaque mois (le 1er)', rhythm: 'un classeur par mois, le 1er', keep: 12 }
];

/**
 * Administration › Sauvegarde, carte « Export de la comptabilité dans SharePoint » (administrateurs seulement ; le
 * serveur refuse les autres) : vers 1 h, à la fréquence choisie — chaque jour, chaque samedi ou le 1er du mois —, le
 * serveur dépose de lui-même le classeur complet de la comptabilité — celui de « Tout exporter » — dans le dossier
 * réservé de SharePoint, copie de secours lisible sans l'application. La carte porte l'interrupteur (réglage commun
 * `accountingExportEnabled`), la fréquence (`accountingExportFrequency`), le dossier, le dernier export réussi, la
 * dernière erreur survenue depuis, et « Exporter maintenant » (le même dépôt, à la demande). Un export manqué n'est
 * dit que par le rapport hebdomadaire des administrateurs : la carte dit s'il est désactivé (`adminReportEnabled`).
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
  protected readonly frequencies = FREQUENCIES;

  private get frequency() {
    return FREQUENCIES.find((f) => f.value === this.state.accountingExportFrequency) ?? FREQUENCIES[1];
  }

  /** Rythme de l'export, dit dans l'aide de l'interrupteur. */
  protected get rhythm(): string {
    return this.frequency.rhythm;
  }

  /**
   * Nombre de classeurs gardés : celui que rend le serveur pour la fréquence affichée ; tant que son état n'est pas lu,
   * ou pas encore relu après un changement de fréquence, le nombre habituel de cette fréquence.
   */
  protected get kept(): number {
    const s = this.status;
    return s && s.frequency === this.state.accountingExportFrequency ? s.keep : this.frequency.keep;
  }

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
        this.state.showToast(value ? 'Export automatique de la comptabilité activé' : 'Export automatique de la comptabilité désactivé');
      },
      error: (e: HttpErrorResponse) => {
        // Une case sans modèle ne revient pas d'elle-même à un réglage resté le même
        input.checked = this.state.accountingExportEnabled;
        this.state.onWriteError(e);
      }
    });
  }

  /**
   * Liste « Fréquence » : réglage commun (PUT /api/settings), puis relecture de l'état — le nombre de classeurs gardés
   * suit la fréquence. Refusée, la liste revient à sa place.
   */
  protected setFrequency(select: HTMLSelectElement): void {
    const value = select.value as AccountingExportFrequency;
    this.state.saveSettings({ accountingExportFrequency: value }).subscribe({
      next: (settings) => {
        this.state.applySettings(settings);
        const chosen = FREQUENCIES.find((f) => f.value === this.state.accountingExportFrequency);
        this.state.showToast(`Export de la comptabilité : ${(chosen?.label ?? '').toLowerCase()}`);
        if (!this.busy) {
          this.load();
        }
      },
      error: (e: HttpErrorResponse) => {
        // Une liste sans modèle ne revient pas d'elle-même à un réglage resté le même
        select.value = this.state.accountingExportFrequency;
        this.state.onWriteError(e);
      }
    });
  }

  /** « Exporter maintenant » : même dépôt que le passage planifié (POST /api/backup/accounting-export). */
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
