import { ChangeDetectionStrategy, Component, DestroyRef, OnInit, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { AppearanceService } from '../services/appearance.service';
import { AppStateService } from '../services/app-state.service';
import { PlanningApiService } from '../services/planning-api.service';
import { IconComponent } from '../components/icon.component';
import { MultiChoiceComponent, MultiChoiceOption } from '../components/multi-choice.component';
import { PluralPipe } from '../components/plural.pipe';
import { AppSettings, SignInFailure, SignInReason } from '../models/planning.models';
import { saveAndroidBlob } from '../utils/android';
import { downloadBlob } from '../utils/csv';
import { screenRefresh } from '../utils/screen-refresh';
import { normalizeForSearch } from '../utils/text';
import { NBSP, plural } from '../utils/typography';

const DAY_MS = 86_400_000;
/** Lignes affichées d'abord, et ajoutées à chaque « de plus » */
const SLICE = 100;

/** Ligne du journal et ses textes, composés une fois. */
interface Line extends SignInFailure {
  time: number;
  /** « 26/12/2026 16:22 » */
  when: string;
  /** « depuis 16:02 » : première des tentatives réunies, si elle n'est pas de la même minute */
  since: string;
  countryLabel: string;
  search: string;
}

type SortKey = 'time' | 'reasonLabel' | 'username' | 'ip' | 'countryLabel' | 'host' | 'attempts';

/** Colonnes triables ; `first` : sens du premier clic (dates et nombres : du plus grand au plus petit). */
const COLUMNS: { key: SortKey; label: string; first: 1 | -1 }[] = [
  { key: 'time', label: 'Date', first: -1 },
  { key: 'reasonLabel', label: 'Motif', first: 1 },
  { key: 'username', label: 'Compte', first: 1 },
  { key: 'ip', label: 'Adresse IP', first: 1 },
  { key: 'countryLabel', label: 'Pays', first: 1 },
  { key: 'host', label: 'Nom DNS', first: 1 },
  { key: 'attempts', label: 'Tentatives', first: -1 }
];

const HELP: { [reason in SignInReason]: string } = {
  NO_ACCESS: 'Microsoft a reconnu le compte, mais il ne fait partie d\'aucun groupe qui donne accès à l\'application.',
  DENIED: 'La personne a annulé la connexion, ou une règle de Microsoft 365 l\'a refusée. Le code précise lequel des deux cas.',
  EXPIRED: 'La page de connexion est restée ouverte trop longtemps, ou a été ouverte deux fois. Sans gravité si le cas est isolé.',
  INVALID: 'La réponse reçue ne correspond pas à la demande : adresse recopiée ou modifiée, ou réglage de l\'application à vérifier dans Entra ID.',
  RIGHTS_UNREADABLE: 'Microsoft a reconnu le compte, mais n\'a pas donné la liste de ses groupes. À vérifier si cela se répète.',
  OTHER: 'Erreur que l\'application ne classe pas ; son code aide à la retrouver dans la documentation de Microsoft.'
};

/**
 * Administration › Sécurité : connexions échouées vues par l'application (`GET /api/admin/sign-in-failures`), leur
 * export, leur effacement, et leurs réglages (conservation, alerte par e-mail). Un mot de passe refusé par Microsoft
 * n'arrive jamais ici : l'écran le dit et renvoie au journal de Microsoft.
 *
 * Tri, recherche et filtres se font dans le navigateur (2 000 lignes au plus) et ne sont pas gardés. « Exporter » et
 * « Effacer » portent sur les lignes cochées, sinon sur celles que les filtres laissent ; le bouton le dit. La sélection
 * se vide quand un filtre change : on n'efface jamais une ligne que l'écran ne montre plus.
 *
 * Chargé à la demande. La coquille détruit l'écran dès que le compte ou la « Vue » change : rien ne reste en mémoire.
 */
@Component({
  selector: 'section[app-sign-in-failures]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, MultiChoiceComponent, PluralPipe],
  templateUrl: './sign-in-failures.component.html',
  changeDetection: ChangeDetectionStrategy.Eager
})
export class SignInFailuresComponent implements OnInit {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  private readonly api = inject(PlanningApiService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly columns = COLUMNS;
  protected readonly help = HELP;
  protected readonly retentions = [1, 3, 6, 12];
  protected readonly slice = SLICE;

  /** Tout le journal ; absent tant qu'il n'a pas été lu */
  protected lines?: Line[];
  /** Lignes que laissent la recherche et les filtres, triées ; `shown` : celles qui sont à l'écran */
  protected filtered: Line[] = [];
  protected shown: Line[] = [];
  protected loading = false;
  protected failed = false;
  /** Export ou effacement en route */
  protected busy = false;
  protected recent = { attempts: 0, addresses: 0, accounts: 0 };

  protected search = '';
  /** Jours ; 0 : toutes les dates */
  protected period = 0;
  protected reasons: (string | number)[] = [];
  protected countries: (string | number)[] = [];
  protected reasonOptions: MultiChoiceOption[] = [];
  protected countryOptions: MultiChoiceOption[] = [];
  protected filtersOpen = false;
  protected sortKey: SortKey = 'time';
  protected sortDir: 1 | -1 = -1;
  protected picked = new Set<number>();

  private limit = SLICE;
  private requested = 0;
  private destroyed = false;
  private readonly collator = new Intl.Collator('fr', { numeric: true, sensitivity: 'base' });
  private readonly dateTime = new Intl.DateTimeFormat('fr-FR', { dateStyle: 'short', timeStyle: 'short' });
  private readonly time = new Intl.DateTimeFormat('fr-FR', { timeStyle: 'short' });
  private readonly regions = new Intl.DisplayNames(['fr'], { type: 'region' });

  ngOnInit(): void {
    this.destroyRef.onDestroy(() => (this.destroyed = true));
    this.load();
    screenRefresh.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => {
      if (!this.busy) {
        this.load();
      }
    });
  }

  protected load(): void {
    const request = ++this.requested;
    this.loading = true;
    this.api.signInFailures().pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (rows) => {
        if (request === this.requested) {
          this.loading = this.failed = false;
          this.apply(rows);
        }
      },
      error: (e: HttpErrorResponse) => {
        if (request === this.requested) {
          this.loading = false;
          this.failed = true;
          // Une liste déjà lue reste affichée : seul le message passager dit l'échec
          if (this.lines) {
            this.state.onReadError(e);
          }
        }
      }
    });
  }

  private apply(rows: SignInFailure[]): void {
    this.lines = rows.map((row) => this.lineOf(row));
    const since = Date.now() - 30 * DAY_MS;
    const recent = this.lines.filter((l) => l.time >= since);
    const different = (values: string[]): number => new Set(values.filter((v) => v)).size;
    this.recent = {
      attempts: recent.reduce((sum, l) => sum + l.attempts, 0),
      addresses: different(recent.map((l) => l.ip)),
      accounts: different(recent.map((l) => l.username))
    };
    this.reasonOptions = this.options((l) => l.reason, (l) => l.reasonLabel);
    this.countryOptions = this.options((l) => l.country, (l) => l.countryLabel || 'Pays inconnu');
    // Un choix qui n'est plus proposé ne filtre plus en silence
    this.reasons = this.reasons.filter((v) => this.reasonOptions.some((o) => o.value === v));
    this.countries = this.countries.filter((v) => this.countryOptions.some((o) => o.value === v));
    this.recompute();
    this.picked = new Set(this.filtered.filter((l) => this.picked.has(l.id)).map((l) => l.id));
  }

  private lineOf(row: SignInFailure): Line {
    const first = new Date(row.firstAt), last = new Date(row.lastAt);
    const when = this.dateTime.format(last);
    const countryLabel = row.country ? this.regions.of(row.country) ?? row.country : '';
    return {
      ...row, when, countryLabel, time: last.getTime(),
      since: row.attempts > 1 && this.dateTime.format(first) !== when ? `depuis ${this.time.format(first)}` : '',
      search: normalizeForSearch([when, row.reasonLabel, row.code, row.username, row.ip, countryLabel, row.host].join('\n'))
    };
  }

  /** Choix d'un filtre : les valeurs présentes dans le journal, par ordre alphabétique, la valeur absente en dernier. */
  private options(value: (l: Line) => string, label: (l: Line) => string): MultiChoiceOption[] {
    const found = new Map((this.lines ?? []).map((l) => [value(l), label(l)]));
    return [...found].map(([v, text]) => ({ value: v, label: text }))
      .sort((a, b) => Number(!a.value) - Number(!b.value) || this.collator.compare(a.label, b.label));
  }

  private recompute(): void {
    const text = normalizeForSearch(this.search.trim());
    const since = this.period ? Date.now() - this.period * DAY_MS : 0;
    this.filtered = (this.lines ?? []).filter((l) => l.time >= since && l.search.includes(text)
      && (!this.reasons.length || this.reasons.includes(l.reason))
      && (!this.countries.length || this.countries.includes(l.country))).sort((a, b) => this.compare(a, b));
    this.shown = this.filtered.slice(0, this.limit);
  }

  private compare(a: Line, b: Line): number {
    const x = a[this.sortKey], y = b[this.sortKey];
    // Une valeur inconnue reste à la fin, dans un sens comme dans l'autre
    const order = x === '' || y === '' ? Number(x === '') - Number(y === '')
      : (typeof x === 'number' ? x - Number(y) : this.collator.compare(x, String(y))) * this.sortDir;
    return order || b.time - a.time || b.id - a.id;
  }

  // ===== Recherche, filtres et tri =====

  protected filtersChanged(): void {
    this.picked.clear();
    this.limit = SLICE;
    this.recompute();
  }

  protected get narrowed(): boolean {
    return this.period > 0 || this.reasons.length > 0 || this.countries.length > 0;
  }

  /** Smartphone : replier les filtres les retire, un filtre caché n'est jamais actif. */
  protected toggleFilters(): void {
    this.filtersOpen = !(this.filtersOpen || this.narrowed);
    if (!this.filtersOpen) {
      this.clearChoices();
    }
  }

  protected showAll(): void {
    this.search = '';
    this.filtersOpen = false;
    this.clearChoices();
  }

  private clearChoices(): void {
    this.period = 0;
    this.reasons = [];
    this.countries = [];
    this.filtersChanged();
  }

  protected sortBy(column: { key: SortKey; first: 1 | -1 }): void {
    this.setSort(column.key, this.sortKey === column.key ? (this.sortDir === 1 ? -1 : 1) : column.first);
  }

  /** Smartphone : liste « Trier » (« ip:1 »). */
  protected sortFrom(value: string): void {
    const [key, direction] = value.split(':');
    this.setSort(key as SortKey, direction === '1' ? 1 : -1);
  }

  private setSort(key: SortKey, direction: 1 | -1): void {
    this.sortKey = key;
    this.sortDir = direction;
    this.recompute();
  }

  protected more(): void {
    this.limit += SLICE;
    this.recompute();
  }

  // ===== Sélection =====

  protected pick(id: number, on: boolean): void {
    if (on) {
      this.picked.add(id);
    } else {
      this.picked.delete(id);
    }
  }

  /** Les lignes à l'écran seulement : celles qu'il faut encore demander ne se cochent pas sans être vues. */
  protected pickShown(on: boolean): void {
    this.picked = new Set(on ? this.shown.map((l) => l.id) : []);
  }

  protected get target(): Line[] {
    return this.picked.size ? this.filtered.filter((l) => this.picked.has(l.id)) : this.filtered;
  }

  // ===== Export et effacement =====

  protected export(): void {
    this.busy = true;
    this.api.exportSignInFailures(this.target.map((l) => l.id)).subscribe({
      next: (response) => {
        this.busy = false;
        if (this.destroyed || !response.body) {
          return;
        }
        const name = /filename="([^"]+)"/.exec(response.headers.get('Content-Disposition') ?? '')?.[1] ?? 'connexions-echouees.xlsx';
        const android = saveAndroidBlob(name, response.body, () => !this.destroyed);
        if (android) {
          android.catch(() => this.state.showToast('Le classeur n\'a pas pu être enregistré', AppStateService.ERROR_TOAST_MS));
        } else {
          downloadBlob(name, response.body);
        }
      },
      error: (e: HttpErrorResponse) => {
        this.busy = false;
        this.state.showToast(e.status === 0 ? 'Pas de connexion internet : le classeur n\'a pas pu être préparé'
          : 'Le classeur n\'a pas pu être préparé. La liste vient d\'être relue : réessayez.', AppStateService.ERROR_TOAST_MS);
        this.reread();
      }
    });
  }

  protected erase(lines = this.target): void {
    const attempts = plural(lines.reduce((sum, l) => sum + l.attempts, 0), 'tentative');
    const what = lines.length === 1 ? 'cette ligne'
      : lines.length === this.lines?.length ? `tout le journal : ${plural(lines.length, 'ligne')},` : `ces ${plural(lines.length, 'ligne')},`;
    if (!window.confirm(`Effacer ${what} ${lines.length === 1 ? `(${attempts})` : attempts} ?\n\n`
      + 'Cet effacement ne s\'annule pas. L\'Historique n\'en garde que le nombre.')) {
      return;
    }
    this.busy = true;
    this.api.deleteSignInFailures(lines.map((l) => l.id)).subscribe({
      next: ({ deleted }) => {
        this.busy = false;
        this.state.showToast(plural(deleted, 'tentative effacée', 'tentatives effacées'));
        this.reread();
      },
      error: (e: HttpErrorResponse) => {
        this.busy = false;
        this.state.onWriteError(e);
        this.reread();
      }
    });
  }

  private reread(): void {
    if (!this.destroyed) {
      this.load();
    }
  }

  // ===== Réglages communs (PUT /api/settings) =====

  /** Commandes sans modèle : remises à leur place quand le serveur refuse. */
  protected setRetention(select: HTMLSelectElement): void {
    this.save({ signInRetentionMonths: Number(select.value) },
      () => `Connexions échouées gardées ${this.state.signInRetentionMonths}${NBSP}mois`,
      () => (select.value = String(this.state.signInRetentionMonths)));
  }

  protected setAlert(input: HTMLInputElement): void {
    this.save({ signInAlertEnabled: input.checked },
      () => `Alerte par e-mail ${this.state.signInAlertEnabled ? 'activée' : 'désactivée'}`,
      () => (input.checked = this.state.signInAlertEnabled));
  }

  private save(settings: Partial<AppSettings>, done: () => string, restore: () => void): void {
    this.state.saveSettings(settings).subscribe({
      next: (saved) => {
        this.state.applySettings(saved);
        this.state.showToast(done());
      },
      error: (e: HttpErrorResponse) => {
        restore();
        this.state.onWriteError(e);
      }
    });
  }

  protected trackLine(_: number, line: Line): number {
    return line.id;
  }
}
