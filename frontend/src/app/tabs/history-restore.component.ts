import { plural } from '../utils/typography';
import { PluralPipe } from '../components/plural.pipe';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, DestroyRef, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { ChangeHistoryService, RestorePreview } from '../services/change-history.service';
import { PlanningApiService } from '../services/planning-api.service';
import { downloadBlob } from '../utils/csv';

/** L'aperçu et la confirmation de sauvegarde ne survivent ni à un changement de date, ni au départ de l'écran. */
@Component({
  selector: 'app-history-restore',
  standalone: true,
  imports: [PluralPipe, FormsModule],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './history-restore.component.html',
  styleUrl: './history-restore.component.css'
})
export class HistoryRestoreComponent {
  protected readonly history = inject(ChangeHistoryService);
  private readonly state = inject(AppStateService);
  private readonly api = inject(PlanningApiService);
  private readonly destroy = inject(DestroyRef);

  open = false;
  at = '';
  duration = 1;
  hoursPerUnit = 1;
  preview?: RestorePreview;
  busy = false;
  error = '';
  exported = false;
  verified = false;

  toggle(): void {
    this.open = !this.open;
    this.duration = 1;
    this.hoursPerUnit = 1;
    this.choose('');
  }

  choose(at: string): void {
    this.at = at;
    this.preview = undefined;
    this.exported = this.verified = false;
    this.error = '';
  }

  ago(): void {
    const hours = this.duration * this.hoursPerUnit;
    if (!Number.isInteger(this.duration) || hours < 1 || hours > 30 * 24) {
      this.choose('');
      this.error = 'Indiquez une durée entière et positive, de 30\u00a0jours au maximum.';
      return;
    }
    const parts = new Intl.DateTimeFormat('fr-FR', {
      timeZone: 'Europe/Paris', year: 'numeric', month: '2-digit', day: '2-digit',
      hour: '2-digit', minute: '2-digit', second: '2-digit'
    }).formatToParts(Date.now() - hours * 3_600_000);
    const p = Object.fromEntries(parts.map(part => [part.type, part.value]));
    this.choose(`${p['year']}-${p['month']}-${p['day']}T${p['hour']}:${p['minute']}:${p['second']}`);
  }

  inspect(): void {
    if (!this.at || this.busy) return;
    this.choose(this.at);
    this.busy = true;
    this.api.previewRestore(this.at).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: preview => {
        this.busy = false;
        this.preview = preview;
      },
      error: (e: HttpErrorResponse) => {
        this.busy = false;
        this.error = this.state.serverMessage(e) || 'Aperçu indisponible. Réessayez dans un instant.';
      }
    });
  }

  export(): void {
    if (!this.preview || this.busy) return;
    this.busy = true;
    this.error = '';
    this.verified = this.exported = false;
    this.api.exportBackup().pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: response => {
        this.busy = false;
        if (!response.body?.size || !response.body.type.startsWith('application/json')) {
          this.error = 'Sauvegarde non reçue. La restauration reste bloquée.';
          return;
        }
        const name = /filename="([^"]+)"/.exec(response.headers.get('Content-Disposition') ?? '')?.[1];
        downloadBlob(name || 'sauvegarde.json', response.body);
        this.exported = true;
      },
      error: () => {
        this.busy = false;
        this.error = 'Échec de la sauvegarde. La restauration reste bloquée.';
      }
    });
  }

  when(p: RestorePreview): string {
    return p.at.replace(/^(\d{4})-(\d\d)-(\d\d)T/, '$3/$2/$1 à ');
  }

  confirm(): void {
    const p = this.preview;
    if (!p || this.busy || !this.exported || !this.verified || this.history.undoInProgress) return;
    if (!window.confirm(`Restaurer les données suivies au ${this.when(p)} (Paris) pour tout le monde ?\n\n`
      + `${plural(p.inserts, 'ajout')}, ${plural(p.updates, 'modification')}, ${plural(p.deletes, 'suppression')}.`)) return;
    this.history.restore(p);
    this.toggle();
  }
}
