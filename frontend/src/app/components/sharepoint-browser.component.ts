import { PluralPipe } from './plural.pipe';
import { IconComponent } from './icon.component';
import { Component, EventEmitter, HostBinding, Input, OnInit, Output, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from '../services/planning-api.service';
import { SharePointConfig, SharePointItem } from '../models/planning.models';
import { DOCUMENT_FILE_TYPES, formatFileSize } from '../utils/files';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { readRetrying, screenRefresh } from '../utils/screen-refresh';
import { keepUnits, plural } from '../utils/typography';

/**
 * Documents de l'association (bibliothèque SharePoint) : parcourir les dossiers, rechercher un fichier,
 * déposer des fichiers et créer un dossier. Les fichiers s'ouvrent dans SharePoint (nouvel onglet).
 */
@Component({
  selector: 'app-sharepoint-browser',
  standalone: true,
  imports: [PluralPipe, IconComponent, CommonModule, FormsModule],
  template: `
    <div class="sp">
      <button type="button" class="sp-back-hook" *ngIf="backDepth > 0" hidden aria-hidden="true" tabindex="-1" (click)="goBack()"></button>
      <form class="sp-search" (ngSubmit)="search()">
        <input type="search" name="q" [(ngModel)]="query" placeholder="Rechercher un fichier…" (search)="!query && clearSearch()" />
        <button type="submit" class="sp-btn" [disabled]="!query.trim()">Rechercher</button>
      </form>

      <nav class="sp-crumbs" *ngIf="searchResults === null">
        <ng-container *ngFor="let c of breadcrumb; let last = last">
          <button type="button" class="sp-crumb" [disabled]="last" (click)="open(c.path)">{{ c.name }}</button>
          <span *ngIf="!last" class="sp-sep"><app-icon class="sm" name="chev-right"></app-icon></span>
        </ng-container>
      </nav>
      <div class="sp-crumbs" *ngIf="searchResults !== null">
        <span>{{ searchResults.length | plural:'résultat' }} pour «&nbsp;{{ lastQuery }}&nbsp;»</span>
        <button type="button" class="sp-btn" (click)="clearSearch()">Revenir au dossier</button>
      </div>

      <div class="sp-actions" *ngIf="searchResults === null && canWrite && !pickMode">
        <!-- Smartphone : séparer le gestionnaire de fichiers de la galerie. -->
        <button type="button" class="sp-btn sp-primary" [disabled]="uploading" (click)="file.click()">
          <app-icon class="sm" name="upload"></app-icon> {{ uploading ? 'Envoi en cours…' : (touch ? 'Fichiers…' : 'Déposer des fichiers…') }}
        </button>
        <input #file type="file" multiple hidden [disabled]="uploading" [attr.accept]="touch ? documentTypes : null" (change)="upload(file)" />
        <button type="button" class="sp-btn" *ngIf="touch" [disabled]="uploading" (click)="media.click()"
                title="Ajouter des photos ou vidéos de l'appareil dans ce dossier">
          <app-icon class="sm" name="image"></app-icon> Photos / vidéos…
        </button>
        <input #media type="file" multiple hidden [disabled]="uploading" accept="image/*,video/*" (change)="upload(media)" />
        <button type="button" class="sp-btn" *ngIf="!newFolderOpen" (click)="newFolderOpen = true"><app-icon class="sm" name="plus"></app-icon>Dossier</button>
        <form class="sp-newfolder" *ngIf="newFolderOpen" (ngSubmit)="createFolder()">
          <input name="folder" [(ngModel)]="newFolderName" placeholder="Nom du dossier" autofocus />
          <button type="submit" class="sp-btn" [disabled]="!newFolderName.trim()">Créer</button>
          <button type="button" class="sp-btn" (click)="newFolderOpen = false; newFolderName = ''">Annuler</button>
        </form>
      </div>

      <p class="sp-error" *ngIf="error">{{ error }}</p>
      <p class="sp-info" *ngIf="info">{{ info }}</p>
      <p class="sp-info" *ngIf="loading">Chargement…</p>

      <ul class="sp-list" *ngIf="!loading">
        <li *ngFor="let it of (searchResults ?? items)">
          <button type="button" class="sp-item" (click)="activate(it)">
            <app-icon class="sp-ico" [name]="it.folder ? 'folder' : fileIcon(it)"></app-icon>
            <span class="sp-name">
              {{ it.name }}
              <small *ngIf="searchResults !== null && it.path">{{ it.path }}</small>
            </span>
            <span class="sp-meta">
              <ng-container *ngIf="it.folder">{{ it.childCount ?? 0 | plural:'élément' }}</ng-container>
              <ng-container *ngIf="!it.folder">{{ size(it.size) }}</ng-container>
              <small *ngIf="it.lastModified">{{ it.lastModified | date: 'dd/MM/yyyy' }}<ng-container *ngIf="it.lastModifiedBy"> · {{ it.lastModifiedBy }}</ng-container></small>
            </span>
          </button>
        </li>
        <li class="sp-empty" *ngIf="(searchResults ?? items).length === 0 && !error">
          {{ searchResults !== null ? 'Aucun fichier trouvé.' : 'Ce dossier est vide.' }}
        </li>
      </ul>

      <p class="sp-foot" *ngIf="config?.webUrl && !pickMode">
        <a [href]="config!.webUrl" target="_blank" rel="noopener noreferrer">Ouvrir la bibliothèque dans SharePoint <app-icon class="sm" name="external"></app-icon></a>
      </p>
    </div>
  `,
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [`
    .sp { display: flex; flex-direction: column; gap: 0.6rem; min-width: 0; }
    .sp-search, .sp-actions, .sp-newfolder { display: flex; gap: 0.4rem; flex-wrap: wrap; align-items: center; }
    .sp-search input, .sp-newfolder input { flex: 1; min-width: 8rem; padding: 0.4rem 0.55rem; border: 1px solid rgba(128,128,128,.45);
      border-radius: 6px; background: var(--t-input, transparent); color: inherit; font: inherit; }
    .sp-btn { padding: 0.4rem 0.7rem; border: 1px solid rgba(128,128,128,.45); border-radius: 6px; background: transparent;
      color: inherit; font: inherit; font-size: 0.9rem; cursor: pointer; white-space: nowrap; }
    .sp-btn:disabled, .sp-btn.disabled { opacity: .5; cursor: default; }
    .sp-primary { background: var(--primary); border-color: var(--primary); color: var(--on-primary); }
    .sp-crumbs { display: flex; flex-wrap: wrap; align-items: center; gap: 0.25rem; font-size: 0.92rem; }
    .sp-crumb { border: none; background: none; color: var(--t-accent, var(--primary-text)); cursor: pointer; padding: 0.1rem 0.2rem; font: inherit; }
    .sp-crumb:disabled { color: inherit; font-weight: 600; cursor: default; }
    .sp-sep { opacity: .6; }
    .sp-list { list-style: none; margin: 0; padding: 0; border: 1.5px solid rgba(128,128,128,.35); border-radius: 8px;
      max-height: 55vh; overflow-y: auto; }
    .sp-list li + li { border-top: 2px solid rgba(128,128,128,.35); }
    .sp-item { flex: 0 0 auto; display: flex; width: 100%; gap: 0.6rem; align-items: center; padding: 0.6rem 0.7rem; border: none; background: none;
      color: inherit; font: inherit; text-align: left; cursor: pointer; }
    .sp-item:hover { background: rgba(128,128,128,.12); }
    .sp-ico { font-size: 1.2rem; flex: 0 0 auto; }
    .sp-name { flex: 1; min-width: 0; overflow-wrap: anywhere; }
    .sp-name small, .sp-meta small { display: block; opacity: .7; font-size: 0.78rem; }
    .sp-meta { flex: 0 0 auto; text-align: right; font-size: 0.85rem; opacity: .85; }
    .sp-empty { padding: 0.8rem; opacity: .7; text-align: center; }
    .sp-error { color: var(--danger); margin: 0; }
    .sp-info { margin: 0; opacity: .8; }
    .sp-foot { margin: 0; font-size: 0.88rem; }
    .sp-foot a { color: var(--t-accent, var(--primary-text)); }
    @media (max-width: 600px) { .sp-meta small { display: none; } .sp-list { max-height: 60vh; } }
  `]
})
export class SharePointBrowserComponent implements OnInit {
  /** Configuration de la bibliothèque : nom du dossier racine (fil d'Ariane) et lien « Ouvrir la bibliothèque dans SharePoint » */
  @Input() config: SharePointConfig | null = null;
  /** Dépôt de fichiers et création de dossiers autorisés (false en lecture seule) */
  @Input() canWrite = true;
  /** Sélection d'un fichier (pièce jointe) : un clic sur un fichier le choisit au lieu de l'ouvrir */
  @Input() pickMode = false;
  /** Fichier choisi en mode sélection (pickMode) */
  @Output() picked = new EventEmitter<SharePointItem>();

  /** Écran tactile (smartphone, tablette) */
  readonly touch = typeof matchMedia !== 'undefined' && matchMedia('(pointer: coarse)').matches;
  /** Types de documents : Android ouvre alors le gestionnaire de fichiers plutôt que l'enregistreur ou la galerie. */
  readonly documentTypes = DOCUMENT_FILE_TYPES;

  path = '';
  breadcrumb: { name: string; path: string }[] = [];
  items: SharePointItem[] = [];
  searchResults: SharePointItem[] | null = null;
  query = '';
  lastQuery = '';
  loading = false;
  uploading = false;
  error = '';
  info = '';
  newFolderOpen = false;
  newFolderName = '';

  constructor(private api: PlanningApiService) {
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : ce qui est affiché est relu
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => this.refresh());
  }

  /**
   * Relit le dossier affiché, ou les résultats de la recherche en cours — pas pendant un dépôt, la création d'un dossier
   * ni une lecture déjà en route. La liste reste affichée pendant la lecture (`quiet`) : elle ne disparaît pas pour revenir.
   */
  private refresh(): void {
    if (this.uploading || this.newFolderOpen || this.loading) {
      return;
    }
    if (this.searchResults !== null && this.lastQuery) {
      this.runSearch(this.lastQuery, true);
    } else {
      this.open(this.path, true, false, true);
    }
  }

  /** Nombre de niveaux de retour possibles (sous-dossiers, recherche, formulaire de nouveau dossier). */
  @HostBinding('attr.data-back-depth')
  get backDepth(): number {
    const segments = this.path ? this.path.split('/').filter(Boolean).length : 0;
    return segments + (this.searchResults !== null ? 1 : 0) + (this.newFolderOpen ? 1 : 0);
  }

  /** Geste / bouton retour : revient d'abord au dossier parent (ou quitte la recherche) avant de fermer SharePoint. */
  goBack(): boolean {
    if (this.newFolderOpen) {
      this.newFolderOpen = false;
      this.newFolderName = '';
      return true;
    }
    if (this.searchResults !== null) {
      this.clearSearch();
      return true;
    }
    if (!this.path) {
      return false;
    }
    const idx = this.path.lastIndexOf('/');
    this.open(idx < 0 ? '' : this.path.substring(0, idx));
    return true;
  }

  private openRequest = 0;

  ngOnInit(): void {
    this.open('');
  }

  /**
   * Contenu d'un dossier. Erreur réseau ou serveur (0, 502, 503, 504 ; fréquent au réveil du téléphone ou de l'application
   * installée) : un second essai automatique est fait après une seconde avant d'afficher l'erreur.
   */
  open(path: string, retry = true, keepError = false, quiet = false): void {
    // Numéro de la demande : une réponse (ou un nouvel essai) arrivée après l'ouverture d'un autre dossier est ignorée
    const request = ++this.openRequest;
    // Relecture du dossier affiché (`quiet`) : sa liste reste à l'écran jusqu'à la réponse
    this.loading = !quiet;
    if (!keepError) {
      this.error = '';
    }
    this.api.listSharePoint(path).subscribe({
      next: (f) => {
        if (request !== this.openRequest) {
          return;
        }
        this.path = f.path ?? path;
        this.breadcrumb = f.breadcrumb?.length ? f.breadcrumb : [{ name: this.config?.rootLabel || 'Documents', path: '' }];
        this.items = f.items ?? [];
        this.loading = false;
      },
      error: (e: HttpErrorResponse) => {
        if (request !== this.openRequest) {
          return;
        }
        if (retry && [0, 502, 503, 504].includes(e.status)) {
          // L'actualisation de l'écran, si c'est elle qui relit, attend ce second essai : un échec rattrapé n'est pas dit
          const retried = readRetrying(e.status === 0);
          setTimeout(() => {
            if (request === this.openRequest) {
              this.open(path, false, false, quiet);
            }
            retried();
          }, 1000);
        } else {
          this.fail(e);
        }
      }
    });
  }

  activate(it: SharePointItem): void {
    if (it.folder) {
      const target = it.path != null && this.searchResults !== null
        ? (it.path ? it.path + '/' : '') + it.name
        : (this.path ? this.path + '/' : '') + it.name;
      this.searchResults = null;
      this.open(target);
    } else if (this.pickMode) {
      this.picked.emit(it);
    } else if (it.webUrl) {
      window.open(it.webUrl, '_blank', 'noopener');
    }
  }

  search(): void {
    const q = this.query.trim();
    if (!q) return;
    this.runSearch(q);
  }

  /** `quiet` : relecture des résultats affichés, qui restent à l'écran jusqu'à la réponse (ignorée si la recherche a été quittée). */
  private runSearch(q: string, quiet = false): void {
    this.loading = !quiet;
    this.error = '';
    this.info = '';
    this.api.searchSharePoint(q).subscribe({
      next: (r) => {
        if (quiet && (this.searchResults === null || this.lastQuery !== q)) {
          return;
        }
        this.searchResults = r.items ?? [];
        this.lastQuery = q;
        this.loading = false;
      },
      error: (e) => this.fail(e)
    });
  }

  clearSearch(): void {
    this.searchResults = null;
    this.query = '';
    this.info = '';
  }

  upload(input: HTMLInputElement): void {
    const files = Array.from(input.files ?? []);
    input.value = '';
    if (!files.length) return;
    this.uploading = true;
    this.error = '';
    this.info = '';
    let done = 0;
    const next = (i: number): void => {
      if (i >= files.length) {
        this.uploading = false;
        this.info = `${plural(done, 'fichier déposé', 'fichiers déposés')}.`;
        this.open(this.path);
        return;
      }
      this.api.uploadSharePoint(this.path, files[i]).subscribe({
        next: () => { done++; next(i + 1); },
        error: (e) => { this.uploading = false; this.fail(e, `« ${files[i].name} » : `); this.open(this.path, true, true); }
      });
    };
    next(0);
  }

  createFolder(): void {
    const name = this.newFolderName.trim();
    if (!name) return;
    this.error = '';
    this.api.createSharePointFolder(this.path, name).subscribe({
      next: () => { this.newFolderOpen = false; this.newFolderName = ''; this.open(this.path); },
      error: (e) => this.fail(e)
    });
  }

  /** Taille affichée à côté d'un fichier (vide si inconnue). */
  size(bytes?: number | null): string {
    return bytes == null ? '' : formatFileSize(bytes);
  }

  fileIcon(it: SharePointItem): string {
    const n = it.name.toLowerCase();
    if (/\.(docx?|odt|rtf)$/.test(n)) return 'note';
    if (/\.(xlsx?|ods|csv)$/.test(n)) return 'chart';
    if (/\.(pptx?|odp)$/.test(n)) return 'board';
    if (/\.(png|jpe?g|gif|webp|heic|svg)$/.test(n)) return 'image';
    if (/\.(mp4|mov|avi|mkv)$/.test(n)) return 'video';
    return 'file';
  }

  private fail(e: HttpErrorResponse, prefix = ''): void {
    this.loading = false;
    // (message du serveur : « 50 Mo au plus » — le nombre y reste avec son unité)
    this.error = prefix + ((typeof e.error?.message === 'string' && keepUnits(e.error.message)) || 'Impossible de joindre SharePoint.');
  }
}
