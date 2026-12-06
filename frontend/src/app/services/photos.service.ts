import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { ChatService } from './chat.service';
import { Photo, PhotoComment, PhotoConfig, PhotoDetail, PhotoFacets, PhotoFilters, PhotoMemory, PhotoMonth, PhotoTarget } from '../models/planning.models';
import { exifDate } from './photo-exif';
import { NBSP, keepUnits } from '../utils/typography';

/** Groupe du fil : une activité d'une saison, ou un mois pour les photos sans activité. */
export interface PhotoGroup {
  key: string;
  title: string;
  /** Présentation par jour : activités des photos du jour */
  subtitle?: string;
  seasonYear: number;
  album: string;
  photos: Photo[];
  /** Nombre de photos de l'album (toutes tranches confondues) quand il est connu */
  count: number;
}

export interface PhotoUploadTarget {
  seasonYear: number;
  eventId: number | null;
  caption: string;
  kind?: 'PHOTO' | 'COLLAGE';
}

/** Envoi d'un lot de photos, une après l'autre. */
export interface UploadJob {
  total: number;
  done: number;
  added: number;
  duplicates: number;
  /** Envois échoués, relançables */
  failed: File[];
  /** Fichiers refusés avant l'envoi (format, taille), avec la raison */
  rejected: { name: string; reason: string }[];
  running: boolean;
  error: string;
  /** Envoi arrêté par la personne (fenêtre fermée) : les photos restantes ne partent pas */
  cancelled: boolean;
}

const PAGE = 60;
const ACCEPTED = ['image/jpeg', 'image/png', 'image/webp'];
const ACCEPTED_VIDEOS = ['video/mp4', 'video/quicktime', 'video/webm', 'video/x-m4v'];
const DAYS = ['dimanche', 'lundi', 'mardi', 'mercredi', 'jeudi', 'vendredi', 'samedi'];
const SHORT_MONTHS = ['janv.', 'févr.', 'mars', 'avr.', 'mai', 'juin', 'juil.', 'août', 'sept.', 'oct.', 'nov.', 'déc.'];
/** Archive zip : nombre de photos au plus (limite du serveur). */
const ZIP_MAX = 100;

/** Année de la frise des dates, avec ses mois (le plus récent d'abord). */
export interface PhotoScrubYear {
  year: number;
  count: number;
  months: { month: string; label: string; count: number }[];
}
const MONTHS = ['janvier', 'février', 'mars', 'avril', 'mai', 'juin', 'juillet', 'août', 'septembre', 'octobre', 'novembre', 'décembre'];

/**
 * Galerie photos (Échanges › Photos) : fil par tranches, filtres, dépôt d'un lot, visionneuse.
 * Les images viennent toujours de l'application (/api/photos/…), jamais de SharePoint.
 */
@Injectable({ providedIn: 'root' })
export class PhotosService {
  config: PhotoConfig | null = null;
  filters: PhotoFilters = PhotosService.noFilters();
  items: Photo[] = [];
  total = 0;
  loading = false;
  loaded = false;
  facets: PhotoFacets = { albums: [], uploaders: [] };
  /** Frise des dates : années et mois qui ont des photos, avec les filtres en cours */
  scrub: PhotoScrubYear[] = [];
  /** Souvenirs : photos prises ces jours-ci les années précédentes */
  memories: PhotoMemory[] = [];
  /** Largeur / hauteur des vignettes dont les dimensions ne sont pas dans l'index (lues au chargement de l'image) */
  private readonly ratios = new Map<number, number>();
  /** Augmente quand le format d'une vignette vient d'être connu : la mosaïque est recalculée */
  ratioVersion = 0;
  targets: PhotoTarget[] = [];

  /** Des images n'ont pas pu être lues (droits SharePoint) : bandeau affiché une fois */
  unavailable = false;
  /** La session Microsoft a expiré : bandeau « reconnectez-vous » */
  signedOut = false;
  /** Photos dont l'image n'a pas pu être chargée (cadre « indisponible ») */
  readonly broken = new Set<number>();
  /** Photos dont l'image est redemandée une fois après un premier échec (erreur passagère de SharePoint) */
  private readonly retried = new Set<number>();
  private readonly badges = new WeakMap<Photo, { emoji: string; total: number } | null>();

  /** Photo ouverte dans la visionneuse */
  current: Photo | null = null;
  /** La photo ouverte occupe tout l'écran (sans sa fiche) ; précédente / suivante y restent */
  fullscreen = false;
  /** Quarts de tour donnés à l'affichage de chaque photo ou vidéo (pour soi, le temps de la visite : rien n'est enregistré) */
  private readonly turns = new Map<number, number>();
  /** Commentaires et réactions de la photo ouverte (null pendant le chargement) */
  detail: PhotoDetail | null = null;
  /** Qui a réagi à la photo ouverte, par emoji */
  reactors: { emoji: string; names: string }[] = [];
  commentDraft = '';
  sending = false;
  /** Photo ouverte dans la fenêtre de retouche (pivoter, recadrer) */
  editing: Photo | null = null;

  /** Photos cochées dans le fil (partage, collage, suppression) */
  readonly selection = new Set<number>();
  /** Photos cochées, dans l'ordre du fil */
  selected: Photo[] = [];
  /** Photos du collage en cours de composition (fenêtre ouverte) */
  collage: Photo[] | null = null;
  static readonly COLLAGE_MIN = 2;
  static readonly COLLAGE_MAX = 9;
  slideshow = false;

  uploadOpen = false;
  job: UploadJob | null = null;
  private jobTarget: PhotoUploadTarget | null = null;

  private cachedGroups: PhotoGroup[] = [];
  private cachedOrder: Photo[] = [];
  /** Photos parcourues par la visionneuse quand elle n'a pas été ouverte depuis le fil (souvenirs) */
  private viewList: Photo[] | null = null;
  private request = 0;
  private slideTimer?: ReturnType<typeof setInterval>;
  private probed = false;

  constructor(private api: PlanningApiService, private state: AppStateService, private chat: ChatService) {
    // Présentation changée par un administrateur : le fil est regroupé autrement
    this.state.settingsApplied.subscribe(() => {
      if (this.groupedAs !== this.state.photoLayout) {
        this.regroup();
      }
    });
  }

  /** Présentation choisie par les administrateurs : albums par activité (« immich ») ou fil par jour (« google »). */
  get layout(): 'immich' | 'google' {
    return this.state.photoLayout;
  }

  private groupedAs: 'immich' | 'google' = 'immich';

  /** La messagerie est utilisable : les photos peuvent y être partagées. */
  get canShare(): boolean {
    return this.chat.enabled;
  }

  /** Au plus dix photos par message. */
  get selectionShareable(): boolean {
    return this.selected.length >= 1 && this.selected.length <= ChatService.MAX_SHARED_PHOTOS;
  }

  /** Partage dans la messagerie : choix de la conversation, puis un seul message qui ne recopie pas les images. */
  share(photos: Photo[]): void {
    this.stopSlideshow();
    const fromSelection = photos === this.selected;
    this.chat.openSharePhotos(photos.map((p) => p.id), () => {
      if (fromSelection) {
        this.clearSelection();
      }
    });
  }

  private static noFilters(): PhotoFilters {
    return { season: null, album: null, uploader: null, kind: null, q: '', favorite: false, until: null };
  }

  get enabled(): boolean {
    return !!this.config?.enabled;
  }

  get canAdd(): boolean {
    return this.enabled && !!this.state.me && !this.state.readOnlyView && !this.state.readOnlyBlocked;
  }

  /** La dernière tranche reçue était incomplète, ou n'a rien apporté de nouveau : le fil est au bout */
  private ended = false;
  /**
   * Dernière photo reçue du serveur, telle qu'il l'a rendue : la tranche suivante commence juste après elle. Gardée à
   * part de `items`, dont une photo peut être retirée ou changer de date entre deux tranches.
   */
  private last: Photo | null = null;

  /** Filtres pour lesquels le fil affiché a été lu (une tranche suivante ne vaut que pour eux) */
  private shownFor = '';

  /**
   * Ne se fie pas à `total` : le fil affiché peut contenir des photos que quelqu'un d'autre vient de supprimer. La
   * suite n'existe que pour les filtres avec lesquels le fil affiché a été lu : recherche tapée dont la lecture n'est
   * pas encore partie, filtres remis à zéro en quittant l'écran — la demander alors mêlerait deux fils.
   */
  get hasMore(): boolean {
    return !this.ended && this.last !== null && this.shownFor === JSON.stringify(this.filters);
  }

  /**
   * La première tranche n'a pas pu être lue et rien n'est affiché (arrivée hors connexion, réglages déjà lus) : l'écran
   * le dit et propose de réessayer — se dire vide (« Aucune photo pour l'instant ») serait affirmer ce qu'on ignore.
   */
  feedFailed = false;

  /**
   * Une tranche suivante a échoué et aucune lecture n'a réussi depuis (réseau coupé). L'écran ne redemande alors plus
   * la suite de lui-même : son bouton « Afficher plus », recréé à chaque échec, la relancerait aussitôt — sans fin,
   * des dizaines de fois par seconde. Un appui sur le bouton, lui, réessaie toujours.
   */
  moreFailed = false;

  get filtered(): boolean {
    const f = this.filters;
    return f.season != null || !!f.album || !!f.uploader || !!f.kind || f.favorite || !!f.until || !!f.q.trim();
  }

  /** Nombre de filtres posés (rappelé sur le bouton « Filtres » quand ils sont repliés). */
  get activeFilterCount(): number {
    const f = this.filters;
    return [f.season != null, !!f.album, !!f.uploader, !!f.kind, f.favorite, !!f.q.trim()].filter((on) => on).length;
  }

  /** Les favoris sont personnels : indisponibles en « Vue comme » et en lecture seule. */
  get canFavorite(): boolean {
    return this.canWrite;
  }

  /** Peut commenter et réagir (pas en « Vue comme » ni en lecture seule). */
  get canWrite(): boolean {
    return !!this.state.me && !this.state.readOnlyView && !this.state.readOnlyBlocked;
  }

  /** Arrivée sur l'écran : configuration (une fois), listes des filtres, première tranche. */
  open(): void {
    this.ensureConfig(() => {
      if (this.enabled) {
        this.load();
      }
    });
  }

  /**
   * Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : le fil est relu depuis le début, avec ses
   * filtres — pas pendant une sélection ni un envoi en cours, qu'il déferait. Rend vrai si le fil repart du début alors
   * que des tranches suivantes étaient affichées : l'écran remonte alors en haut (la suite du fil se relit en défilant).
   */
  refresh(): boolean {
    if (!this.config) {
      // Arrivée en échec (les réglages de la galerie n'ont pas pu être lus) : l'actualisation reprend l'arrivée —
      // sauf si elle est encore en route : elle lira tout elle-même
      if (!this.configReading) {
        this.open();
      }
      return false;
    }
    if (!this.enabled || !this.loaded || this.selection.size > 0 || this.job?.running) {
      return false;
    }
    const deep = this.items.length > PAGE;
    this.load();
    return deep;
  }

  /** Les réglages de la galerie n'ont pas pu être lus (arrivée hors connexion) : l'écran le dit, et propose de réessayer */
  configFailed = false;
  /** Leur lecture est en route */
  private configReading = false;

  private ensureConfig(then: () => void = () => undefined): void {
    if (this.config) {
      then();
      return;
    }
    this.configFailed = false;
    this.configReading = true;
    this.api.getPhotoConfig().subscribe({
      next: (config) => {
        this.configReading = false;
        this.config = config;
        then();
      },
      error: () => {
        this.configReading = false;
        this.configFailed = true;
      }
    });
  }

  load(): void {
    this.loadFacets();
    this.fetchPage(0);
    // (lecture en échec : les souvenirs affichés restent — une actualisation hors connexion ne retire rien de l'écran)
    this.api.getPhotoMemories().subscribe({ next: (memories) => (this.memories = memories), error: () => undefined });
  }

  /**
   * Tranche suivante du fil. `auto` : demandée sans geste (le bouton « Afficher plus » approche de l'écran, la
   * visionneuse ou le diaporama arrivent au bout des photos lues) — son échec n'est dit qu'une fois, pas à chaque essai.
   */
  loadMore(auto = false): void {
    if (!this.loading && this.hasMore) {
      this.fetchPage(this.items.length, auto);
    }
  }

  private fetchPage(offset: number, auto = false): void {
    const request = ++this.request;
    const asked = JSON.stringify(this.filters);
    this.loading = true;
    if (offset === 0) {
      this.loadMonths();
      if (asked !== this.shownFor) {
        // Autres filtres : la suite du fil affiché n'est plus la leur
        this.last = null;
      }
      // Mêmes filtres (fil relu : actualisation, dépôt) : `last` et `ended` ne changent qu'à la réponse — une lecture
      // en échec laisse le fil affiché ET sa suite (« Afficher plus de photos ») tels qu'ils étaient
    }
    this.api.getPhotos(this.filters, offset === 0 ? null : this.last, offset, PAGE).subscribe({
      next: (page) => {
        if (request !== this.request) {
          return;
        }
        const known = new Set(offset === 0 ? [] : this.items.map((p) => p.id));
        const fresh = page.items.filter((p) => !known.has(p.id));
        this.items = offset === 0 ? page.items : [...this.items, ...fresh];
        this.total = page.total;
        this.shownFor = asked;
        this.last = page.items[page.items.length - 1] ?? (offset === 0 ? null : this.last);
        // Fin du fil : tranche incomplète, ou première tranche qui contient tout. Filet pour un serveur de la version
        // précédente (tranches par décalage, qu'un dépôt fait glisser) : une tranche sans rien de nouveau arrête aussi
        // le fil, sinon le bas de l'écran redemanderait indéfiniment la même.
        this.ended = page.items.length < PAGE || (offset === 0 ? page.items.length >= page.total : fresh.length === 0);
        this.loading = false;
        this.loaded = true;
        this.moreFailed = false;
        this.feedFailed = false;
        this.regroup();
      },
      error: (e: HttpErrorResponse) => {
        if (request === this.request) {
          this.loading = false;
          this.loaded = true;
          if (offset === 0) {
            // Fil affiché : il reste (l'actualisation dit elle-même son échec). Rien d'affiché : l'écran dit l'échec
            this.feedFailed = this.items.length === 0;
          }
          if (offset > 0) {
            // La suite ne vient pas : on le dit (une fois, quand elle est demandée sans geste), et elle attend un appui
            if (!auto || !this.moreFailed) {
              this.state.onReadError(e);
            }
            this.moreFailed = true;
          }
        }
      }
    });
  }

  private loadFacets(): void {
    // (lecture en échec — actualisation hors connexion — : les listes des filtres affichées restent)
    this.api.getPhotoFacets().subscribe({ next: (facets) => { this.facets = facets; this.regroup(); }, error: () => undefined });
  }

  private monthsRequest = 0;

  /** Frise des dates : mois qui ont des photos avec les filtres en cours (le mois de départ n'en fait pas partie). */
  private loadMonths(): void {
    const request = ++this.monthsRequest;
    this.api.getPhotoMonths(this.filters).subscribe({
      next: (months) => {
        if (request === this.monthsRequest) {
          this.scrub = scrubYears(months);
        }
      },
      // (lecture en échec : la frise affichée reste)
      error: () => undefined
    });
  }

  loadTargets(): void {
    this.api.getPhotoTargets().subscribe({ next: (targets) => (this.targets = targets) });
  }

  /** Changement de compte ou de vue : rien ne reste du profil précédent (droits de modification, images en échec). */
  reset(): void {
    this.request++;
    this.items = [];
    this.total = 0;
    this.last = null;
    this.shownFor = '';
    this.moreFailed = false;
    this.feedFailed = false;
    this.loaded = false;
    this.loading = false;
    this.close();
    this.editing = null;
    this.collage = null;
    this.memories = [];
    this.scrub = [];
    this.ratios.clear();
    this.turns.clear();
    this.clearSelection();
    this.uploadOpen = false;
    this.broken.clear();
    this.retried.clear();
    this.probed = false;
    this.signedOut = false;
    this.unavailable = false;
    this.regroup();
  }

  // ---------------------------------------------------------------- filtres

  resetFilters(): void {
    this.filters = PhotosService.noFilters();
    this.clearSelection();
  }

  setSeason(season: number | null): void {
    // L'activité choisie est gardée si elle a des photos dans cette saison
    const album = this.filters.album;
    const kept = album && (season == null || this.facets.albums.some((a) => a.seasonYear === season && a.album === album)) ? album : null;
    this.filters = { ...this.filters, season, album: kept, until: null };
    this.fetchPage(0);
  }

  toggleFavorites(): void {
    this.filters = { ...this.filters, favorite: !this.filters.favorite, until: null };
    this.fetchPage(0);
  }

  /** Frise des dates : le fil commence à ce mois (« AAAA-MM »), vers le passé ; null : retour aux plus récentes. */
  jumpTo(month: string | null): void {
    if (this.filters.until === month) {
      return;
    }
    this.filters = { ...this.filters, until: month };
    this.fetchPage(0);
  }

  /** Année de la frise affichée : celle du mois choisi, sinon celle de la photo la plus récente du fil. */
  get scrubYear(): number | null {
    const from = this.filters.until ?? this.items[0]?.takenAt ?? null;
    return from ? Number(from.slice(0, 4)) : null;
  }

  /** Activité choisie dans la liste (son nom, toutes saisons confondues), ou vide pour toutes. */
  setAlbum(album: string): void {
    this.filters = { ...this.filters, album: album || null, until: null };
    this.fetchPage(0);
  }

  setUploader(uploader: string): void {
    this.filters = { ...this.filters, uploader: uploader || null, until: null };
    this.fetchPage(0);
  }

  /** Collages seuls, vidéos seules, ou tout (rechoisir le genre affiché l'enlève). */
  toggleKind(kind: 'COLLAGE' | 'VIDEO'): void {
    this.filters = { ...this.filters, kind: this.filters.kind === kind ? null : kind, until: null };
    this.fetchPage(0);
  }

  private searchTimer?: ReturnType<typeof setTimeout>;

  setQuery(q: string): void {
    this.filters = { ...this.filters, q, until: null };
    clearTimeout(this.searchTimer);
    this.searchTimer = setTimeout(() => this.fetchPage(0), 300);
  }

  clearFilters(): void {
    this.resetFilters();
    this.fetchPage(0);
  }

  /** Saisons présentes dans la galerie, la plus récente d'abord. */
  get seasons(): number[] {
    return this.cachedSeasons;
  }

  /** Activités proposées par le filtre : une par nom, toutes saisons confondues (ou celles de la saison choisie). */
  get albums(): { album: string; count: number }[] {
    return this.cachedAlbums;
  }

  private cachedSeasons: number[] = [];
  private cachedAlbums: { album: string; count: number }[] = [];

  seasonLabel(year: number): string {
    return `${year}–${year + 1}`;
  }

  // ---------------------------------------------------------------- fil

  /** Fil regroupé par activité (par mois pour « Autre »), dans l'ordre de la photo la plus récente de chaque groupe. */
  groups(): PhotoGroup[] {
    return this.cachedGroups;
  }

  private regroup(): void {
    const f = this.filters;
    const exact = !f.uploader && !f.kind && !f.q.trim() && !f.favorite && !f.until;
    const groups = new Map<string, PhotoGroup>();
    const byDay = this.layout === 'google';
    this.groupedAs = this.layout;
    const today = localIso(new Date()).slice(0, 10);
    const yesterday = localIso(new Date(Date.now() - 86_400_000)).slice(0, 10);
    for (const p of this.items) {
      if (byDay) {
        // Fil par jour (une année seule pour les photos dont seul le dossier donne l'année)
        const key = yearOnly(p.takenAt) ? p.takenAt.slice(0, 4) : p.takenAt.slice(0, 10);
        let group = groups.get(key);
        if (!group) {
          group = { key, seasonYear: p.seasonYear, album: p.album, photos: [], count: 0,
            title: key === today ? 'Aujourd\'hui' : key === yesterday ? 'Hier' : longDayLabel(p.takenAt) };
          groups.set(key, group);
        }
        group.photos.push(p);
        continue;
      }
      const other = p.eventId == null && p.album === 'Autre';
      const month = p.takenAt.slice(0, 7);
      const key = other ? `${p.seasonYear}|${p.album}|${month}` : `${p.seasonYear}|${p.album}`;
      let group = groups.get(key);
      if (!group) {
        const album = this.facets.albums.find((a) => a.seasonYear === p.seasonYear && a.album === p.album);
        group = {
          key, seasonYear: p.seasonYear, album: p.album, photos: [],
          title: `${p.album} · ${monthLabel(p.takenAt)}`,
          count: !other && exact && album ? album.count : 0
        };
        groups.set(key, group);
      }
      group.photos.push(p);
    }
    this.cachedGroups = [...groups.values()];
    if (byDay) {
      for (const g of this.cachedGroups) {
        const albums = [...new Set(g.photos.map((p) => p.album).filter((a) => a !== 'Autre'))];
        g.subtitle = albums.slice(0, 3).join(' · ') + (albums.length > 3 ? '…' : '');
      }
    }
    this.cachedOrder = this.cachedGroups.flatMap((g) => g.photos);
    if (this.selection.size > 0) {
      this.syncSelection();
    }
    this.cachedSeasons = [...new Set(this.facets.albums.map((a) => a.seasonYear))];
    const byName = new Map<string, number>();
    for (const a of this.facets.albums) {
      if (f.season == null || a.seasonYear === f.season) {
        byName.set(a.album, (byName.get(a.album) ?? 0) + a.count);
      }
    }
    this.cachedAlbums = [...byName].map(([album, count]) => ({ album, count })).sort((a, b) => a.album.localeCompare(b.album, 'fr'));
  }

  /**
   * Largeur / hauteur de la vignette : la mosaïque montre chaque photo en entier, dans des rangées de même hauteur.
   * Dimensions inconnues (photo relue de SharePoint) : format courant, corrigé dès que l'image est chargée.
   */
  ratioOf(p: Photo): number {
    const ratio = p.width && p.height ? p.width / p.height : this.ratios.get(p.id) ?? (p.kind === 'VIDEO' ? 16 / 9 : 1.5);
    return Math.min(4, Math.max(0.45, ratio));
  }

  onThumbLoad(p: Photo, img: HTMLImageElement): void {
    if (!(p.width && p.height) && !this.ratios.has(p.id) && img.naturalWidth > 0 && img.naturalHeight > 0) {
      this.ratios.set(p.id, img.naturalWidth / img.naturalHeight);
      this.ratioVersion++;
    }
  }

  /** Quarts de tour (0 à 3, sens horaire) donnés à l'affichage de cette photo ou vidéo. */
  turnsOf(p: Photo): number {
    return this.turns.get(p.id) ?? 0;
  }

  /** Pivote l'affichage d'un quart de tour vers la droite. Le fichier n'est pas modifié (voir « Retoucher » pour une photo). */
  rotateView(p: Photo): void {
    this.turns.set(p.id, (this.turnsOf(p) + 1) % 4);
  }

  /** Adresse de l'original, lu sur place (vidéo de la visionneuse). */
  contentUrl(p: Photo): string {
    return `/api/photos/${p.id}/content?v=${p.revision}`;
  }

  // ---------------------------------------------------------------- favoris, archive

  /** Ajoute la photo à ses favoris ou l'en retire. */
  toggleFavorite(p: Photo): void {
    if (!this.canFavorite) {
      return;
    }
    this.api.setPhotoFavorite(p.id, !p.favorite).subscribe({
      next: (photo) => {
        this.replace(photo);
        this.state.showToast(photo.favorite ? 'Ajoutée à vos favoris' : 'Retirée de vos favoris');
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** L'archive zip porte sur 100 photos au plus. */
  get selectionZippable(): boolean {
    return this.selected.length >= 1 && this.selected.length <= ZIP_MAX;
  }

  /** Archive zip des originaux des photos cochées. */
  get zipUrl(): string {
    return `/api/photos/zip?ids=${this.selected.map((p) => p.id).join(',')}`;
  }

  thumbUrl(p: Photo, size: 's' | 'l'): string {
    return `/api/photos/${p.id}/thumb?size=${size}&v=${p.revision}${this.retried.has(p.id) ? '&r=1' : ''}`;
  }

  downloadUrl(p: Photo): string {
    return `/api/photos/${p.id}/content?download=1`;
  }

  altOf(p: Photo): string {
    return p.caption || `${p.kind === 'COLLAGE' ? 'Collage' : p.kind === 'VIDEO' ? 'Vidéo' : 'Photo'} — ${p.album}, ${dayLabel(p.takenAt)}`;
  }

  dayOf(p: Photo): string {
    return dayLabel(p.takenAt);
  }

  /**
   * Image illisible : cadre « indisponible ». La première fois, une lecture de contrôle dit pourquoi (session Microsoft
   * expirée, ou droits SharePoint insuffisants) pour afficher le bon bandeau.
   */
  onImageError(p: Photo): void {
    // Premier échec : l'image est redemandée une fois, un peu plus tard (SharePoint surchargé, coupure brève)
    if (!this.retried.has(p.id)) {
      setTimeout(() => this.retried.add(p.id), 1200);
      return;
    }
    this.broken.add(p.id);
    if (this.probed) {
      return;
    }
    this.probed = true;
    fetch(this.thumbUrl(p, 's'), { credentials: 'same-origin' })
      .then((response) => {
        this.signedOut = response.status === 401;
        // 404 : le membre n'a pas accès au dossier (ou le fichier n'existe plus) ; autre erreur : SharePoint ne répond pas
        this.unavailable = response.status === 404;
      })
      .catch(() => undefined);
  }

  // ---------------------------------------------------------------- visionneuse

  openPhoto(p: Photo): void {
    this.viewList = null;
    this.fullscreen = false;
    this.show(p);
  }

  /** Ouvre une photo d'un souvenir : précédente / suivante parcourent ce souvenir. */
  openMemory(memory: PhotoMemory, p: Photo): void {
    this.viewList = memory.photos;
    this.fullscreen = false;
    this.show(p);
  }

  memoryLabel(memory: PhotoMemory): string {
    return memory.yearsAgo === 1 ? 'Il y a un an' : `Il y a ${memory.yearsAgo}${NBSP}ans`;
  }

  /** Photos parcourues par la visionneuse. */
  private get order(): Photo[] {
    return this.viewList ?? this.cachedOrder;
  }

  /** Ouvre une photo par son identifiant (lien direct, messagerie), même si elle n'est pas dans la tranche affichée. */
  openById(id: number): void {
    this.ensureConfig();
    this.api.getPhoto(id).subscribe({
      next: (detail) => {
        this.viewList = null;
        this.fullscreen = false;
        this.current = detail.photo;
        this.commentDraft = '';
        this.applyDetail(detail);
      },
      error: () => this.state.showToast('Cette photo n\'existe plus')
    });
  }

  close(): void {
    this.fullscreen = false;
    this.viewList = null;
    this.current = null;
    this.detail = null;
    this.reactors = [];
    this.commentDraft = '';
    this.stopSlideshow();
  }

  /** Affiche une photo dans la visionneuse et charge ses commentaires et réactions. */
  private show(p: Photo | null): void {
    this.current = p;
    if (!p) {
      this.stopSlideshow();
    }
    this.detail = null;
    this.reactors = [];
    this.commentDraft = '';
    if (p) {
      const id = p.id;
      this.api.getPhoto(id).subscribe({
        next: (detail) => {
          if (this.current?.id === id) {
            this.applyDetail(detail);
          }
        }
      });
    }
  }

  private applyDetail(detail: PhotoDetail): void {
    this.detail = detail;
    const emojis = this.config?.emojis ?? [];
    this.reactors = emojis
      .map((emoji) => ({ emoji, names: detail.reactions.filter((r) => r.emoji === emoji).map((r) => r.name).join(', ') }))
      .filter((r) => r.names);
    this.replace(detail.photo);
  }

  /** Pose sa réaction, la remplace, ou la retire si c'est déjà la sienne. */
  react(emoji: string): void {
    const p = this.current;
    if (p && this.canWrite) {
      this.api.reactToPhoto(p.id, emoji).subscribe({
        next: (detail) => this.afterWrite(p.id, detail),
        error: (e: HttpErrorResponse) => this.state.onWriteError(e)
      });
    }
  }

  sendComment(): void {
    const p = this.current;
    const body = this.commentDraft.trim();
    if (!p || !body || this.sending) {
      return;
    }
    this.sending = true;
    this.api.addPhotoComment(p.id, body).subscribe({
      next: (detail) => {
        this.sending = false;
        if (this.current?.id === p.id) {
          this.commentDraft = '';
        }
        this.afterWrite(p.id, detail);
      },
      error: (e: HttpErrorResponse) => {
        this.sending = false;
        this.state.onWriteError(e);
      }
    });
  }

  deleteComment(c: PhotoComment): void {
    const p = this.current;
    if (!p || !window.confirm('Supprimer ce commentaire ?')) {
      return;
    }
    this.api.deletePhotoComment(c.id).subscribe({
      next: (detail) => this.afterWrite(p.id, detail),
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** Enregistre la fiche (légende, saison, activité, date) ; `done` après succès. */
  saveInfo(p: Photo, info: { caption: string; seasonYear: number; eventId: number | null; takenAt: string; keepAlbum?: boolean }, done: () => void): void {
    this.api.updatePhoto(p.id, info).subscribe({
      next: (photo) => {
        this.replace(photo);
        if (this.detail?.photo.id === photo.id) {
          this.detail = { ...this.detail, photo };
        }
        this.loadFacets();
        this.state.showToast('Photo mise à jour');
        done();
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  // ---------------------------------------------------------------- relecture de SharePoint (administrateurs)

  rescanning = false;

  /** Relecture de SharePoint : réservée aux administrateurs. */
  get canRescan(): boolean {
    return this.canAdd && this.state.isAdmin;
  }

  /** Suppression : réservée au bureau et aux administrateurs. */
  get canDelete(): boolean {
    return this.canAdd && this.state.isBureau;
  }

  /** Compare SharePoint et la galerie, annonce les écarts, puis les applique après confirmation. */
  rescan(): void {
    if (this.rescanning) {
      return;
    }
    this.rescanning = true;
    this.api.getPhotoRescan().subscribe({
      next: (preview) => {
        if (preview.toAdd === 0 && preview.toRemove === 0 && preview.toUpdate === 0) {
          this.rescanning = false;
          this.state.showToast('La galerie correspond à SharePoint : rien à faire');
          return;
        }
        const lines = [
          preview.toAdd > 0 ? `• ${preview.toAdd} fichier${preview.toAdd > 1 ? 's' : ''} de SharePoint (images, vidéos) à ajouter à la galerie, `
            + 'classés d\'après les noms de leurs dossiers (année, activité)' : '',
          preview.toUpdate > 0 ? `• ${preview.toUpdate} photo${preview.toUpdate > 1 ? 's' : ''} à mettre à jour : `
            + 'dossier d\'une autre année ou d\'une autre activité, ou fichier modifié dans SharePoint' : '',
          preview.toRemove > 0 ? `• ${preview.toRemove} photo${preview.toRemove > 1 ? 's' : ''} à retirer de la galerie : `
            + `${preview.toRemove > 1 ? 'leurs fichiers n\'existent' : 'son fichier n\'existe'} plus dans SharePoint `
            + '(commentaires et réactions compris)' : ''
        ].filter((l) => l);
        if (!window.confirm(`Relecture de SharePoint\n\n${lines.join('\n')}\n\nAppliquer ?`)) {
          this.rescanning = false;
          return;
        }
        this.api.rescanPhotos().subscribe({
          next: (result) => {
            this.rescanning = false;
            this.state.showToast(`Galerie mise à jour : ${result.added} ajoutée${result.added > 1 ? 's' : ''}, `
              + `${result.removed} retirée${result.removed > 1 ? 's' : ''}, ${result.updated} mise${result.updated > 1 ? 's' : ''} à jour`);
            this.clearSelection();
            this.load();
          },
          error: (e: HttpErrorResponse) => {
            this.rescanning = false;
            this.state.onWriteError(e);
          }
        });
      },
      error: (e: HttpErrorResponse) => {
        this.rescanning = false;
        this.state.onReadError(e);
      }
    });
  }

  // ---------------------------------------------------------------- sélection et collage

  toggleSelect(p: Photo): void {
    if (!this.selection.delete(p.id)) {
      this.selection.add(p.id);
    }
    this.syncSelection();
  }

  clearSelection(): void {
    this.selection.clear();
    this.selected = [];
  }

  /** Toutes les photos du groupe sont cochées. */
  groupSelected(g: PhotoGroup): boolean {
    return g.photos.length > 0 && g.photos.every((p) => this.selection.has(p.id));
  }

  /** Coche toutes les photos du groupe (un jour), ou les décoche si elles le sont toutes. */
  toggleGroup(g: PhotoGroup): void {
    const all = this.groupSelected(g);
    for (const p of g.photos) {
      if (all) {
        this.selection.delete(p.id);
      } else {
        this.selection.add(p.id);
      }
    }
    this.syncSelection();
  }

  private syncSelection(): void {
    this.selected = this.cachedOrder.filter((p) => this.selection.has(p.id));
    for (const id of [...this.selection]) {
      if (!this.selected.some((p) => p.id === id)) {
        this.selection.delete(id);
      }
    }
  }

  /** Un collage se compose de 2 à 9 photos (pas de vidéo). */
  get canCollage(): boolean {
    return this.selected.length >= PhotosService.COLLAGE_MIN && this.selected.length <= PhotosService.COLLAGE_MAX
      && this.selected.every((p) => p.kind !== 'VIDEO');
  }

  openCollage(photos: Photo[]): void {
    if (photos.length >= PhotosService.COLLAGE_MIN && photos.length <= PhotosService.COLLAGE_MAX) {
      this.loadTargets();
      this.collage = photos;
    }
  }

  /** Enregistre l'image composée comme une photo « Collage » de la galerie, puis l'ouvre ; `done(true)` si c'est fait. */
  saveCollage(blob: Blob, name: string, target: PhotoUploadTarget, width: number, height: number, done: (ok: boolean) => void): void {
    this.api.uploadPhoto(blob, name, { ...target, kind: 'COLLAGE' }, { takenAt: localIso(new Date()), width, height }).subscribe({
      next: (result) => {
        this.state.showToast(result.duplicate ? 'Ce collage est déjà dans la galerie' : 'Collage ajouté à la galerie');
        this.collage = null;
        this.clearSelection();
        this.load();
        this.openById(result.photo.id);
        done(true);
      },
      error: (e: HttpErrorResponse) => {
        this.state.onWriteError(e);
        done(false);
      }
    });
  }

  /** Supprime les photos cochées (bureau et administrateurs seulement). */
  async removeSelected(): Promise<void> {
    const mine = this.selected.filter((p) => p.deletable);
    if (!this.canDelete || mine.length === 0) {
      this.state.showToast('Seul le bureau peut supprimer des photos');
      return;
    }
    const plural = mine.length > 1;
    if (!window.confirm(`Supprimer ${mine.length} photo${plural ? 's' : ''} de la galerie ?\n\n`
      + `${plural ? 'Elles partent' : 'Elle part'} dans la corbeille de SharePoint.`)) {
      return;
    }
    const gone: number[] = [];
    let refusal: HttpErrorResponse | null = null;
    for (const p of mine) {
      try {
        await firstValueFrom(this.api.deletePhoto(p.id));
        gone.push(p.id);
      } catch (e) {
        refusal = e instanceof HttpErrorResponse ? e : refusal;
      }
    }
    this.forget(gone);
    this.clearSelection();
    this.loadFacets();
    if (refusal) {
      this.state.onWriteError(refusal);
    } else {
      this.state.showToast(`${gone.length} photo${gone.length > 1 ? 's supprimées' : ' supprimée'}`);
    }
  }

  openEditor(p: Photo): void {
    this.stopSlideshow();
    this.fullscreen = false;
    this.editing = p;
  }

  /** Envoie la photo retouchée ; `done(true)` quand elle a remplacé l'ancienne. */
  saveEdited(p: Photo, blob: Blob, width: number, height: number, done: (ok: boolean) => void): void {
    this.api.replacePhotoContent(p.id, blob, p.name, width, height).subscribe({
      next: (photo) => {
        this.broken.delete(photo.id);
        this.turns.delete(photo.id);
        this.replace(photo);
        this.state.showToast('Photo enregistrée');
        done(true);
      },
      error: (e: HttpErrorResponse) => {
        this.state.onWriteError(e);
        done(false);
      }
    });
  }

  private afterWrite(photoId: number, detail: PhotoDetail): void {
    if (this.current?.id === photoId) {
      this.applyDetail(detail);
    } else {
      this.replace(detail.photo);
    }
  }

  /** Nombre total de réactions d'une photo et emoji le plus choisi (pastille de la vignette). */
  reactionBadge(p: Photo): { emoji: string; total: number } | null {
    // Même objet à chaque appel pour une même photo (le modèle l'appelle à chaque détection de changement)
    let badge = this.badges.get(p);
    if (badge === undefined) {
      badge = this.computeBadge(p);
      this.badges.set(p, badge);
    }
    return badge;
  }

  private computeBadge(p: Photo): { emoji: string; total: number } | null {
    let total = 0;
    let top = '';
    let best = 0;
    for (const emoji of Object.keys(p.reactions)) {
      total += p.reactions[emoji];
      if (p.reactions[emoji] > best) {
        best = p.reactions[emoji];
        top = emoji;
      }
    }
    return total > 0 ? { emoji: top, total } : null;
  }


  get position(): number {
    return this.current ? this.order.findIndex((p) => p.id === this.current!.id) : -1;
  }

  get hasPrevious(): boolean {
    return this.position > 0;
  }

  get hasNext(): boolean {
    const at = this.position;
    return at >= 0 && (at < this.order.length - 1 || (!this.viewList && this.hasMore));
  }

  previous(): void {
    if (this.hasPrevious) {
      this.show(this.order[this.position - 1]);
    }
  }

  next(): void {
    const at = this.position;
    if (at >= 0 && at < this.order.length - 1) {
      this.show(this.order[at + 1]);
      // La suite du fil se charge avant d'atteindre la dernière photo connue
      if (!this.viewList && at + 3 >= this.order.length) {
        this.loadMore(true);
      }
    } else if (!this.viewList && this.hasMore) {
      this.loadMore();
    } else {
      this.stopSlideshow();
    }
  }

  /** Diaporama : la photo suivante, en passant les vidéos (elles se lisent à la demande). */
  private slide(): void {
    const at = this.position;
    const after = at < 0 ? -1 : this.order.findIndex((p, i) => i > at && p.kind !== 'VIDEO');
    if (after >= 0) {
      this.show(this.order[after]);
      if (!this.viewList && after + 3 >= this.order.length) {
        this.loadMore(true);
      }
    } else if (!this.viewList && this.hasMore) {
      this.loadMore(true);
    } else {
      this.stopSlideshow();
    }
  }

  toggleSlideshow(): void {
    if (this.slideshow) {
      this.stopSlideshow();
      return;
    }
    this.slideshow = true;
    this.slideTimer = setInterval(() => this.slide(), 4000);
  }

  stopSlideshow(): void {
    this.slideshow = false;
    clearInterval(this.slideTimer);
  }

  remove(p: Photo): void {
    if (!window.confirm('Supprimer cette photo de la galerie ?\n\nElle part dans la corbeille de SharePoint.')) {
      return;
    }
    this.api.deletePhoto(p.id).subscribe({
      next: () => {
        const at = this.position;
        this.forget([p.id]);
        if (this.current?.id === p.id) {
          this.show(this.order[Math.min(at, this.order.length - 1)] ?? null);
        }
        this.loadFacets();
        this.state.showToast('Photo supprimée');
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** Retire des photos du fil affiché (après suppression). */
  private forget(ids: number[]): void {
    const gone = new Set(ids);
    this.items = this.items.filter((p) => !gone.has(p.id));
    this.total = Math.max(0, this.total - ids.length);
    if (this.viewList) {
      this.viewList = this.viewList.filter((p) => !gone.has(p.id));
    }
    this.memories = this.memories.map((m) => ({ ...m, photos: m.photos.filter((p) => !gone.has(p.id)) })).filter((m) => m.photos.length > 0);
    this.regroup();
  }

  /** Remplace une photo du fil par sa version à jour. */
  replace(photo: Photo): void {
    // Filtre « Favoris » : une photo retirée des favoris quitte le fil (pas la visionneuse)
    const dropped = this.filters.favorite && !photo.favorite && this.items.some((p) => p.id === photo.id);
    this.items = dropped ? this.items.filter((p) => p.id !== photo.id) : this.items.map((p) => (p.id === photo.id ? photo : p));
    if (dropped) {
      this.total = Math.max(0, this.total - 1);
    }
    if (this.viewList) {
      this.viewList = this.viewList.map((p) => (p.id === photo.id ? photo : p));
    }
    if (this.memories.some((m) => m.photos.some((p) => p.id === photo.id))) {
      this.memories = this.memories.map((m) => ({ ...m, photos: m.photos.map((p) => (p.id === photo.id ? photo : p)) }));
    }
    if (this.current?.id === photo.id) {
      this.current = photo;
    }
    this.regroup();
  }

  // ---------------------------------------------------------------- dépôt

  openUpload(): void {
    this.job = null;
    this.uploadOpen = true;
    this.loadTargets();
  }

  closeUpload(): void {
    if (this.job?.running) {
      this.job.cancelled = true;
    }
    this.uploadOpen = false;
  }

  /** Envoie les fichiers un par un ; les formats refusés et les fichiers trop gros sont écartés avant l'envoi. */
  upload(files: File[], target: PhotoUploadTarget): UploadJob {
    const max = this.config?.maxBytes ?? 25 * 1024 * 1024;
    const maxVideo = this.config?.maxVideoBytes ?? 100 * 1024 * 1024;
    const job: UploadJob = { total: 0, done: 0, added: 0, duplicates: 0, failed: [], rejected: [], running: true, error: '', cancelled: false };
    const accepted: File[] = [];
    for (const file of files) {
      const video = ACCEPTED_VIDEOS.includes(file.type);
      if (!video && !ACCEPTED.includes(file.type)) {
        job.rejected.push({ name: file.name, reason: 'format non accepté (photos JPEG, PNG, WebP ; vidéos MP4, MOV, WebM)' });
      } else if (file.size > (video ? maxVideo : max)) {
        job.rejected.push({ name: file.name, reason: `plus de ${Math.round((video ? maxVideo : max) / 1024 / 1024)}${NBSP}Mo` });
      } else {
        accepted.push(file);
      }
    }
    job.total = accepted.length;
    this.job = job;
    this.jobTarget = target;
    void this.send(job, accepted, target);
    return job;
  }

  /** Relance les envois échoués du lot. */
  retry(): void {
    const job = this.job;
    if (!job || job.running || !this.jobTarget) {
      return;
    }
    const files = job.failed;
    job.failed = [];
    job.done -= files.length;
    job.running = true;
    job.error = '';
    job.cancelled = false;
    void this.send(job, files, this.jobTarget);
  }

  private async send(job: UploadJob, files: File[], target: PhotoUploadTarget): Promise<void> {
    for (const file of files) {
      if (job.cancelled) {
        job.failed.push(file);
        job.done++;
        continue;
      }
      try {
        const meta = await describe(file);
        const result = await firstValueFrom(this.api.uploadPhoto(file, file.name, target, meta));
        if (result.duplicate) {
          job.duplicates++;
        } else {
          job.added++;
        }
      } catch (e) {
        // (phrase du serveur : « 25 Mo au plus », « en 24 heures » — le nombre y reste avec son unité)
        const message = e instanceof HttpErrorResponse && typeof e.error?.message === 'string' ? keepUnits(e.error.message) : '';
        if (e instanceof HttpErrorResponse && e.status === 400) {
          // Refus définitif (ce n'est pas une image, limite atteinte…) : relancer ne servirait à rien
          job.rejected.push({ name: file.name, reason: message || 'refusée' });
        } else {
          job.failed.push(file);
          job.error = message || 'Envoi interrompu : vérifiez la connexion puis relancez';
        }
      }
      job.done++;
    }
    job.running = false;
    if (job.added > 0) {
      this.load();
    }
  }
}

/** Date de prise de vue (EXIF, sinon date du fichier) et dimensions de l'image. */
async function describe(file: File): Promise<{ takenAt: string | null; width: number | null; height: number | null }> {
  let takenAt = await exifDate(file);
  if (!takenAt && file.lastModified) {
    takenAt = localIso(new Date(file.lastModified));
  }
  let width: number | null = null;
  let height: number | null = null;
  if (file.type.startsWith('video/')) {
    // Dimensions d'une vidéo : inconnues ici ; la mosaïque prend le format de son image d'aperçu
    return { takenAt, width, height };
  }
  try {
    const bitmap = await createImageBitmap(file);
    width = bitmap.width;
    height = bitmap.height;
    bitmap.close();
  } catch {
    // dimensions inconnues : la photo est déposée quand même
  }
  return { takenAt, width, height };
}

/** Frise des dates : les mois reçus (le plus récent d'abord), regroupés par année. */
function scrubYears(months: PhotoMonth[]): PhotoScrubYear[] {
  const years: PhotoScrubYear[] = [];
  for (const m of months) {
    const year = Number(m.month.slice(0, 4));
    let entry = years[years.length - 1];
    if (!entry || entry.year !== year) {
      entry = { year, count: 0, months: [] };
      years.push(entry);
    }
    entry.count += m.count;
    entry.months.push({ month: m.month, label: SHORT_MONTHS[Number(m.month.slice(5, 7)) - 1] ?? m.month, count: m.count });
  }
  return years;
}

export function localIso(d: Date): string {
  const two = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${two(d.getMonth() + 1)}-${two(d.getDate())}T${two(d.getHours())}:${two(d.getMinutes())}:${two(d.getSeconds())}`;
}

/**
 * Date posée par la relecture de SharePoint quand seule l'année (ou la saison) du dossier est connue : le premier d'un
 * mois, à minuit. Elle s'affiche comme une année seule.
 */
function yearOnly(iso: string): boolean {
  return iso.slice(8, 10) === '01' && iso.slice(11, 19) === '00:00:00';
}

function monthLabel(iso: string): string {
  return yearOnly(iso) ? iso.slice(0, 4) : `${MONTHS[Number(iso.slice(5, 7)) - 1] ?? ''} ${iso.slice(0, 4)}`;
}

/** « Samedi 14 novembre 2026 » (une année seule quand le jour n'est pas connu). */
function longDayLabel(iso: string): string {
  if (yearOnly(iso)) {
    return iso.slice(0, 4);
  }
  const d = new Date(Number(iso.slice(0, 4)), Number(iso.slice(5, 7)) - 1, Number(iso.slice(8, 10)));
  const day = DAYS[d.getDay()];
  return `${day.charAt(0).toUpperCase()}${day.slice(1)} ${dayLabel(iso)}`;
}

function dayLabel(iso: string): string {
  return yearOnly(iso) ? iso.slice(0, 4) : `${Number(iso.slice(8, 10))} ${monthLabel(iso)}`;
}
