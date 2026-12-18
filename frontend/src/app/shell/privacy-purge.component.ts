import { ChangeDetectionStrategy, Component, DestroyRef, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { HttpErrorResponse } from '@angular/common/http';
import { injectGym } from '../../modules';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { PrivacyPurgeProposal } from '../models/planning.models';
import { AdherentsService } from '../services/adherents.service';
import { AppStateService } from '../services/app-state.service';
import { ChangeHistoryService } from '../services/change-history.service';
import { NavService } from '../services/nav.service';
import { PlanningApiService } from '../services/planning-api.service';
import { screenRefresh } from '../utils/screen-refresh';

/** Administration › Saison et seuils : l'aperçu et la sélection ne vivent que le temps de cette visite. */
@Component({
  selector: 'section[app-privacy-purge]',
  standalone: true,
  imports: [IconComponent, PersonComponent],
  templateUrl: './privacy-purge.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  host: { class: 'card set-card privacy-purge' }
})
export class PrivacyPurgeComponent {
  protected readonly nav = inject(NavService);
  private readonly state = inject(AppStateService);
  private readonly api = inject(PlanningApiService);
  private readonly history = inject(ChangeHistoryService);
  private readonly adherents = inject(AdherentsService);
  private readonly gym = injectGym();
  private readonly destroyRef = inject(DestroyRef);
  private readonly admin = this.state.me?.username;

  protected rows?: PrivacyPurgeProposal[];
  protected readonly selected = new Set<string>();
  protected reading = false;
  protected saving = false;
  protected readError = '';
  protected refusal = '';
  protected result = '';

  constructor() {
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => {
      if (this.rows || this.readError) this.review();
    });
  }

  private get sameAdmin(): boolean {
    return !this.state.accountLeft && this.state.isAdmin && !this.state.readOnlyView && this.state.me?.username === this.admin;
  }

  protected review(): void {
    if (!this.sameAdmin || this.reading || this.saving) return;
    this.result = this.refusal = '';
    this.load();
  }

  private load(): void {
    this.reading = true;
    this.api.previewPrivacyPurge().pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (rows) => {
        this.reading = false;
        if (!this.sameAdmin) return;
        this.readError = '';
        this.rows = rows;
        if (this.selected.size && rows.filter(row => this.selected.has(row.token)).length !== this.selected.size) {
          this.selected.clear();
          this.refusal = 'Une fiche a changé. Vérifiez la liste et refaites votre sélection.';
        }
      },
      error: (e: HttpErrorResponse) => {
        this.reading = false;
        if (!this.sameAdmin) return;
        this.readError = this.state.serverMessage(e) || 'Impossible de relire les fiches. Réessayez dans un instant.';
      }
    });
  }

  protected choose(token: string, checked: boolean): void {
    if (checked) this.selected.add(token);
    else this.selected.delete(token);
  }

  protected purge(): void {
    const count = this.selected.size;
    if (!count || !this.sameAdmin || this.reading || this.readError || this.saving) return;
    const scope = count === 1 ? '1 fiche cochée' : `${count} fiches cochées`;
    if (!window.confirm(`${scope}. Effacer définitivement les données indiquées, y compris dans « ${this.nav.labelOfTab('history')} » ?\n\n`
      + 'Les noms et les paiements seront conservés. Vous ne pourrez pas annuler cet effacement.')) return;

    this.saving = true;
    this.result = this.refusal = '';
    this.api.purgePrivateData([...this.selected]).subscribe({
      next: ({ purged }) => {
        this.result = `Purge terminée : ${purged} ${purged === 1 ? 'fiche traitée' : 'fiches traitées'}.`;
        this.afterWrite();
      },
      error: (e: HttpErrorResponse) => {
        this.refusal = this.state.serverMessage(e) || 'Purge non confirmée. Vérifiez les dernières actions avant de réessayer.';
        this.afterWrite();
      }
    });
  }

  /** Même après avoir quitté cet écran, ne pas garder les anciennes données d'une purge qui a pu aboutir. */
  private afterWrite(): void {
    this.saving = false;
    this.selected.clear();
    this.rows = undefined;
    if (!this.sameAdmin) return;
    this.adherents.reloadAfterPurge();
    this.gym?.reloadAfterPurge();
    this.history.reloadAfterPurge();
    if (this.destroyRef.destroyed) {
      this.state.showToast(this.result || this.refusal);
    } else {
      this.load();
    }
  }
}
