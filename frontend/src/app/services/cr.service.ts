import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { CrLink, PinnedCr, Season, SharePointItem } from '../models/planning.models';
import { DOCUMENT_FILE_TYPES, formatFileSize } from '../utils/files';
import { localPrefs } from '../utils/storage';
import { scrollBehavior } from '../utils/motion';

/**
 * Onglet CR : liens vers les comptes rendus (injecté sous le nom `cr`).
 *  - liste chargée à l'ouverture de l'onglet (GET /api/cr-links) ; liens SharePoint résolus en arrière-plan
 *    (GET /api/sharepoint/resolve) pour ouvrir directement le document ;
 *  - fenêtre « Nouveau compte rendu » (AddCrDialogComponent) : fichier choisi dans SharePoint ou envoyé depuis l'appareil
 *    (POST /api/sharepoint/folders et /api/sharepoint/upload), puis POST /api/cr-links ;
 *  - modification et suppression par le bureau (PUT/DELETE /api/cr-links/{id}) ;
 *  - compte rendu épinglé (`pinned`, GET /api/cr-links/pinned, relu avec la liste) : le bureau épingle un compte rendu
 *    par la fenêtre « Épingler » (PinCrDialogComponent : case « Prévenir les membres », PUT /api/cr-links/{id}/pin) ou
 *    le désépingle (DELETE /api/cr-links/{id}/pin) ; un seul à la fois. Il est aussi en haut de l'Accueil
 *    (HomePinnedCrComponent : « Lire le compte rendu », ✕ qui le masque pour soi, POST /api/cr-links/pinned/{pinId}/dismiss)
 *    et dans la cloche (NotificationsService) tant que la personne ne l'a pas ouvert sur cet appareil ;
 *  - lien direct ?ouvrir=cr&id= (DeepLinkService) : le compte rendu est mis en évidence dans la liste (`focusId`), dans
 *    sa saison s'il est l'épinglé d'une autre saison.
 */
@Injectable({ providedIn: 'root' })
export class CrService {
  constructor(
    private api: PlanningApiService,
    private state: AppStateService
  ) {
    // Les comptes rendus sont rattachés à une saison : relus quand une autre saison est choisie
    state.seasonSelected.subscribe(() => {
      if (state.activeTab === 'cr') {
        this.loadCrLinks();
      }
    });
  }

  // ===== Liste des comptes rendus =====

  /** Onglet « CR » : liens vers les comptes rendus */
  crLinks: CrLink[] = [];
  /** Chargement de la liste en cours */
  crLoading = false;
  /** Formulaire « Ajouter un compte rendu » */
  newCrLink: CrLink = { title: '', url: '', meetingDate: null };
  /** Fenêtre « Ajouter un compte rendu » ouverte */
  showAddCrModal = false;
  /** Bureau : compte rendu en cours de modification (copie modifiable) */
  crDraft?: CrLink;
  /** Ajout ou modification d'un compte rendu en cours : boutons désactivés (pas de double envoi) */
  crSaving = false;

  // ===== Compte rendu épinglé =====

  /** Compte rendu épinglé (null : aucun) */
  pinned: PinnedCr | null = null;
  /** Bureau : compte rendu à épingler (fenêtre « Épingler » ouverte) */
  pinDraft?: CrLink;
  /** Fenêtre « Épingler » : prévenir les membres (cochée à chaque ouverture) */
  pinNotify = true;
  /** Épinglage ou désépinglage en cours : boutons désactivés (pas de double envoi) */
  pinSaving = false;
  /** Lien direct : compte rendu mis en évidence dans la liste (effacé quand on quitte l'écran) */
  focusId?: number;
  /** Saison affichée avant qu'un lien direct ne passe à celle du compte rendu (rétablie en quittant l'écran) */
  private seasonBeforeLink?: Season;
  private linkSeasonId?: number;
  /** Change à chaque épingle notée « ouverte » sur l'appareil (clé du cache de la cloche) */
  openedVersion = 0;
  private static readonly OPENED_KEY = 'crPinOpened';
  /** Épingles dont le compte rendu a été ouvert sur cet appareil (les plus récentes) : l'annonce de la cloche est retirée */
  private openedPins: number[] = JSON.parse(localPrefs.get(CrService.OPENED_KEY) || '[]') as number[];

  /**
   * Adresse d'ouverture des comptes rendus SharePoint (lien de partage → adresse du document, comme dans la fenêtre
   * « Documents ») : résolue en arrière-plan au chargement de l'onglet, pour que le toucher ouvre le document aussitôt
   * (une ouverture après une attente serait bloquée par le navigateur du téléphone). Clé : lien enregistré.
   */
  private crOpenUrls = new Map<string, string>();

  private resolveCrLinks(links: CrLink[]): void {
    for (const l of links) {
      if (!this.crOpenUrls.has(l.url) && /^https:\/\/[^/]+\.sharepoint\.com\//i.test(l.url)) {
        this.crOpenUrls.set(l.url, l.url);
        this.api.resolveSharePointLink(l.url).subscribe({
          next: (r) => r.webUrl && this.crOpenUrls.set(l.url, r.webUrl),
          error: () => undefined
        });
      }
    }
  }

  /** Adresse ouverte au toucher d'un compte rendu : celle du document SharePoint si elle est connue, sinon le lien. */
  crOpenUrl(l: CrLink): string {
    return this.crOpenUrls.get(l.url) ?? l.url;
  }

  /** Ouvre le compte rendu dans un nouvel onglet (ou l'application Word / PDF du téléphone), comme la fenêtre SharePoint. */
  openCr(l: CrLink, event?: Event): void {
    event?.preventDefault();
    if (this.pinned && l.id === this.pinned.id) {
      this.markPinOpened(this.pinned.pinId);
    }
    window.open(this.crOpenUrl(l), '_blank', 'noopener');
  }

  /** Bandeau de l'Accueil : le compte rendu épinglé, sauf s'il a été masqué (null : rien à montrer). */
  get pinnedBanner(): PinnedCr | null {
    return this.pinned && !this.pinned.dismissed ? this.pinned : null;
  }

  /** « Lire le compte rendu » (bandeau, cloche) : ouvre le document comme depuis la liste. */
  openPinned(): void {
    const p = this.pinned;
    if (p) {
      this.openCr({ id: p.id, title: p.title, url: p.url, meetingDate: p.meetingDate });
    }
  }

  /** ✕ du bandeau : masqué pour soi, jusqu'à un nouvel épinglage. */
  dismissPinned(): void {
    const p = this.pinned;
    if (!p) {
      return;
    }
    this.pinned = { ...p, dismissed: true };
    this.api.dismissPinnedCr(p.pinId).subscribe({ error: (e) => console.error(e) });
  }

  /** Le compte rendu de cette épingle a été ouvert sur cet appareil. */
  isPinOpened(pinId: number): boolean {
    return this.openedPins.includes(pinId);
  }

  private markPinOpened(pinId: number): void {
    if (this.openedPins.includes(pinId)) {
      return;
    }
    this.openedPins = [...this.openedPins, pinId].slice(-50);
    localPrefs.set(CrService.OPENED_KEY, JSON.stringify(this.openedPins));
    this.openedVersion++;
  }

  /**
   * Lien direct ?ouvrir=cr&id= (l'écran est déjà ouvert) : le compte rendu est mis en évidence, amené à l'écran, et son
   * lien reçoit le focus ; s'il est l'épinglé d'une autre saison que celle affichée, la liste passe à sa saison, le
   * temps de l'écran : elle n'est pas mémorisée, et celle d'avant revient en quittant l'écran (`leave`).
   */
  focusCr(id: number): void {
    this.focusId = id;
    this.api.getPinnedCr().subscribe({
      next: (pinned) => {
        this.pinned = pinned ?? null;
        const shown = this.state.selectedSeasonId ?? this.state.dashboard?.season?.id;
        const season = pinned?.id === id && pinned.seasonId != null && pinned.seasonId !== shown
          ? this.state.seasons.find((s) => s.id === pinned.seasonId) : undefined;
        if (season) {
          this.seasonBeforeLink = this.state.season;
          this.linkSeasonId = season.id;
          this.state.selectSeason(season, false);
        } else {
          this.revealFocus();
        }
      },
      error: () => this.revealFocus()
    });
  }

  /**
   * Écran quitté : plus de mise en évidence ; la saison montrée par un lien direct laisse place à celle d'avant, sauf
   * si la personne en a choisi une autre entre-temps.
   */
  leave(): void {
    this.focusId = undefined;
    const before = this.seasonBeforeLink;
    this.seasonBeforeLink = undefined;
    if (before && this.state.selectedSeasonId === this.linkSeasonId) {
      this.state.selectSeason(before, false);
    }
  }

  /** Amène à l'écran le compte rendu mis en évidence et donne le focus à son lien, s'il est dans la liste. */
  private revealFocus(): void {
    const id = this.focusId;
    if (id === undefined || !this.crLinks.some((l) => l.id === id)) {
      return;
    }
    setTimeout(() => {
      const row = document.querySelector<HTMLElement>(`[data-cr-id="${id}"]`);
      row?.scrollIntoView({ behavior: scrollBehavior(), block: 'center' });
      row?.querySelector<HTMLElement>('.cr-link')?.focus({ preventScroll: true });
    }, 80);
  }

  /** GET /api/cr-links. */
  loadCrLinks(): void {
    this.crLoading = true;
    this.loadPinned();
    this.api.getCrLinks(this.state.selectedSeasonId ?? this.state.dashboard?.season?.id).subscribe({
      next: (links) => {
        this.crLinks = links;
        this.crLoading = false;
        this.resolveCrLinks(links);
        this.revealFocus();
      },
      error: (e: HttpErrorResponse) => {
        this.crLoading = false;
        this.state.onReadError(e);
      }
    });
  }

  /** GET /api/cr-links/pinned : compte rendu épinglé (relu avec la liste, après chaque modification). */
  loadPinned(): void {
    this.api.getPinnedCr().subscribe({
      next: (pinned) => {
        this.pinned = pinned ?? null;
        if (pinned) {
          // Ouvert depuis l'Accueil ou la cloche : même adresse que depuis la liste (document SharePoint résolu)
          this.resolveCrLinks([{ title: pinned.title, url: pinned.url }]);
        }
      },
      error: () => undefined
    });
  }

  /** Bureau : ouvre la fenêtre « Épingler » pour ce compte rendu (« Prévenir les membres » cochée). */
  openPinDialog(l: CrLink): void {
    this.pinNotify = true;
    this.pinDraft = l;
  }

  /** Titre du compte rendu épinglé que l'épinglage remplacerait (null : aucun). */
  get pinReplaces(): string | null {
    return this.pinned && this.pinned.id !== this.pinDraft?.id ? this.pinned.title : null;
  }

  /** PUT /api/cr-links/{id}/pin : épingle le compte rendu de la fenêtre, en prévenant les membres si la case est cochée. */
  confirmPin(): void {
    const id = this.pinDraft?.id;
    if (!id || this.pinSaving) {
      return;
    }
    const notify = this.pinNotify;
    this.pinSaving = true;
    this.api.pinCr(id, notify).subscribe({
      next: (pinned) => {
        this.pinSaving = false;
        this.pinDraft = undefined;
        this.pinned = pinned;
        this.loadCrLinks();
        this.state.showToast(notify ? 'Compte rendu épinglé — membres prévenus' : 'Compte rendu épinglé');
      },
      error: (e: HttpErrorResponse) => {
        this.pinSaving = false;
        this.state.onWriteError(e);
      }
    });
  }

  /** DELETE /api/cr-links/{id}/pin : retire l'épingle de ce compte rendu. */
  unpin(l: CrLink): void {
    if (!l.id || this.pinSaving) {
      return;
    }
    this.pinSaving = true;
    this.api.unpinCr(l.id).subscribe({
      next: () => {
        this.pinSaving = false;
        if (this.pinned?.id === l.id) {
          this.pinned = null;
        }
        this.loadCrLinks();
        this.state.showToast('Compte rendu désépinglé');
      },
      error: (e: HttpErrorResponse) => {
        this.pinSaving = false;
        this.state.onWriteError(e);
      }
    });
  }

  /** Ouvre la fenêtre « Ajouter un compte rendu » (formulaire vide). */
  openAddCrModal(): void {
    this.newCrLink = { title: '', url: '', meetingDate: null };
    this.crFile = undefined;
    this.crPicker = false;
    this.crUploading = false;
    this.showAddCrModal = true;
  }

  // ===== Nouveau compte rendu : fichier choisi dans SharePoint ou envoyé depuis l'appareil =====

  /** Dossier SharePoint où sont déposés les comptes rendus envoyés depuis l'appareil (créé au premier envoi). */
  static readonly CR_FOLDER = 'Comptes rendus';
  /** Types de documents : sur Android, ouvre le gestionnaire de fichiers plutôt que l'enregistreur ou la galerie. */
  readonly documentFileTypes = DOCUMENT_FILE_TYPES;
  readonly formatFileSize = formatFileSize;
  /** Fichier retenu pour le compte rendu (nom, taille, adresse SharePoint) */
  crFile?: { name: string; size?: number | null; source: 'sharepoint' | 'device' };
  /** Navigateur SharePoint affiché dans la fenêtre (choix d'un fichier) */
  crPicker = false;
  /** Envoi du fichier de l'appareil vers SharePoint en cours */
  crUploading = false;

  /** Titre proposé à partir du nom du fichier (sans extension), si aucun titre n'est saisi. */
  private suggestCrTitle(fileName: string): void {
    if (!this.newCrLink.title.trim()) {
      this.newCrLink.title = fileName.replace(/\.[^.]+$/, '');
    }
  }

  /** Fichier choisi dans la bibliothèque SharePoint : son adresse devient le lien du compte rendu. */
  pickCrFile(item: SharePointItem): void {
    if (!item.webUrl) {
      this.state.showToast('Adresse du fichier indisponible');
      return;
    }
    this.newCrLink.url = item.webUrl;
    this.crFile = { name: item.name, size: item.size, source: 'sharepoint' };
    this.crPicker = false;
    this.suggestCrTitle(item.name);
  }

  /**
   * Fichier de l'appareil : déposé dans SharePoint (dossier « Comptes rendus », créé s'il n'existe pas), puis son adresse
   * devient le lien du compte rendu. POST /api/sharepoint/folders puis /api/sharepoint/upload.
   */
  uploadCrFile(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = '';
    if (!file) {
      return;
    }
    this.crUploading = true;
    this.crPicker = false;
    this.api.uploadToRootFolder(CrService.CR_FOLDER, file).subscribe({
      next: (item) => {
        this.crUploading = false;
        if (!item.webUrl) {
          this.state.showToast('Fichier déposé, mais son adresse SharePoint est indisponible');
          return;
        }
        this.newCrLink.url = item.webUrl;
        this.crFile = { name: item.name, size: item.size ?? file.size, source: 'device' };
        this.suggestCrTitle(file.name);
      },
      error: (e: HttpErrorResponse) => {
        this.crUploading = false;
        this.state.showToast(e.error?.message ?? "Envoi du fichier vers SharePoint impossible");
      }
    });
  }

  clearCrFile(): void {
    this.crFile = undefined;
    this.newCrLink.url = '';
  }

  /** POST /api/cr-links (titre et lien https:// obligatoires). */
  addCrLink(): void {
    const link = this.newCrLink;
    if (this.crSaving) {
      return;
    }
    if (!link.title.trim() || !/^https?:\/\/\S+$/i.test(link.url.trim())) {
      this.state.showToast('Indiquez un titre et un lien https:// (ex. lien de partage SharePoint)');
      return;
    }
    this.crSaving = true;
    this.api.createCrLink({ title: link.title.trim(), url: link.url.trim(), meetingDate: link.meetingDate || null }, this.state.selectedSeasonId ?? this.state.dashboard?.season?.id).subscribe({
      error: (e: HttpErrorResponse) => {
        this.crSaving = false;
        this.state.onWriteError(e);
      },
      next: () => {
        this.crSaving = false;
        this.newCrLink = { title: '', url: '', meetingDate: null };
        this.showAddCrModal = false;
        this.loadCrLinks();
        this.state.showToast('Compte rendu ajouté');
      }
    });
  }

  // ===== Modification et suppression (bureau) =====

  /** Passe le compte rendu en modification (copie modifiable). */
  editCrLink(link: CrLink): void {
    this.crDraft = { ...link };
  }

  /** PUT /api/cr-links/{id}. */
  saveCrLink(): void {
    const d = this.crDraft;
    if (!d?.id || this.crSaving) {
      return;
    }
    if (!d.title.trim() || !/^https?:\/\/\S+$/i.test(d.url.trim())) {
      this.state.showToast('Indiquez un titre et un lien https://');
      return;
    }
    this.crSaving = true;
    this.api.updateCrLink(d.id, { title: d.title.trim(), url: d.url.trim(), meetingDate: d.meetingDate || null }).subscribe({
      error: (e: HttpErrorResponse) => {
        this.crSaving = false;
        this.state.onWriteError(e);
      },
      next: () => {
        this.crSaving = false;
        this.crDraft = undefined;
        this.loadCrLinks();
        this.state.showToast('Compte rendu modifié');
      }
    });
  }

  /** DELETE /api/cr-links/{id} après confirmation. */
  deleteCrLink(link: CrLink): void {
    if (!link.id || !window.confirm(`Supprimer le lien « ${link.title} » ?`)) {
      return;
    }
    this.api.deleteCrLink(link.id).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.loadCrLinks();
        this.state.showToast('Lien supprimé');
      }
    });
  }
}
