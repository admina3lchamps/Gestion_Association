import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Subject } from 'rxjs';
import { DeviceAppearance, PhotoSize, UiCloseMode, UiDensity, UiDetailNav, UiSubNav } from '../models/planning.models';
import { PlanningApiService } from './planning-api.service';
import { isAndroidApp } from '../utils/android';
import { applyMotion, MotionMode, motionModeOf } from '../utils/motion';
import { localPrefs } from '../utils/storage';

/** Apparence : densité, taille du texte, flèches des fiches et fermeture des fenêtres (smartphone) */
export interface Appearance {
  density: UiDensity;
  closeMode: UiCloseMode;
  /** Taille du texte (ordinateur et smartphone), en % de la taille normale (FONT_SCALES) */
  fontScale: number;
  /** Fiches : flèches ‹ › en haut à droite (« top »), grandes flèches sur les côtés (« sides »), ou aucune (« none ») */
  detailNav: UiDetailNav;
  /** Fiches : glisser vers la gauche / la droite passe à l'élément suivant / précédent */
  detailSwipe: boolean;
  /** Smartphone : onglets d'une rubrique en barre défilante ou en menu (bouton ☰) */
  subNav: UiSubNav;
}

/** Tailles du texte proposées (Paramètres › Apparence), en % de la taille normale */
const FONT_SCALES = [85, 100, 110, 120, 135, 150];

/** Tailles des vignettes de la galerie photos (curseur de l'écran Photos), de la plus petite à la plus grande */
export const PHOTO_SIZES: PhotoSize[] = ['xsmall', 'small', 'large', 'xlarge'];

/**
 * Apparence de l'application gérée séparément par utilisateur pour l'ordinateur (`desktop`) et pour le smartphone
 * (`mobile`), avec détection automatique du type d'appareil :
 *  - sur smartphone (`isMobile === true`), seul le thème smartphone de l'utilisateur est lu, affiché et enregistré ;
 *  - sur ordinateur (`isMobile === false`), seul le thème ordinateur de l'utilisateur est lu, affiché et enregistré.
 * Les préférences sont mises en cache localement (démarrage instantané sans flash) et synchronisées sur le compte de
 * l'utilisateur (`GET /api/me` et `PUT /api/me/appearance`).
 */
@Injectable({ providedIn: 'root' })
export class AppearanceService {
  /** Compte administrateur (même en « Vue : … ») : peut essayer une apparence ; renseigné par AppStateService.applyMe */
  adminAccount = false;
  /** Affichage smartphone détecté automatiquement (écran ≤ 768 px ou WebView mobile étroite) */
  isMobile = false;
  readonly deviceChanged = new Subject<void>();

  /** Indique que l'utilisateur est connecté et hors mode « Vue comme… » : sauvegarde serveur active */
  private canSyncToServer = false;

  private static readonly DESKTOP_STORAGE_KEY = 'appearance.desktop';
  private static readonly MOBILE_STORAGE_KEY = 'appearance.mobile';

  /** Préférences personnelles pour l'ordinateur */
  desktopPersonal: DeviceAppearance = {};
  /** Préférences personnelles pour le smartphone */
  mobilePersonal: DeviceAppearance = {};

  /** Thème sombre actif pour l'appareil courant */
  dark = false;

  constructor(private api: PlanningApiService) {
    const mobileQuery = window.matchMedia('(max-width: 768px)');
    this.isMobile = this.detectMobile(mobileQuery.matches);

    this.desktopPersonal = this.readLocalDevice(AppearanceService.DESKTOP_STORAGE_KEY);
    this.mobilePersonal = this.readLocalDevice(AppearanceService.MOBILE_STORAGE_KEY);

    mobileQuery.addEventListener('change', (e) => {
      const nextMobile = this.detectMobile(e.matches);
      if (this.isMobile !== nextMobile) {
        this.isMobile = nextMobile;
        this.syncActiveDeviceTheme();
        this.deviceChanged.next();
      }
    });

    this.syncActiveDeviceTheme();
  }

  private detectMobile(mediaMatches: boolean): boolean {
    if (mediaMatches) {
      return true;
    }
    const ua = navigator.userAgent || '';
    const isPhoneUa = /Android.*Mobile|iPhone|iPod|Windows Phone/i.test(ua);
    return isPhoneUa && window.innerWidth <= 900;
  }

  private readLocalDevice(key: string): DeviceAppearance {
    try {
      const raw = localPrefs.get(key);
      return raw ? JSON.parse(raw) ?? {} : {};
    } catch {
      return {};
    }
  }

  /** Type d'appareil actuellement détecté (`mobile` ou `desktop`). */
  get activeDevice(): 'desktop' | 'mobile' {
    return this.isMobile ? 'mobile' : 'desktop';
  }

  /** Applique les préférences personnelles reçues de GET /api/me pour les deux types d'appareils. */
  loadUserAppearances(
    desktop: DeviceAppearance | null | undefined,
    mobile: DeviceAppearance | null | undefined,
    readOnlyView: boolean
  ): void {
    this.canSyncToServer = !readOnlyView;
    this.left = false;
    if (desktop !== undefined) {
      this.desktopPersonal = desktop ? { ...desktop } : {};
      this.writeLocalDevice(AppearanceService.DESKTOP_STORAGE_KEY, this.desktopPersonal);
    }
    if (mobile !== undefined) {
      this.mobilePersonal = mobile ? { ...mobile } : {};
      this.writeLocalDevice(AppearanceService.MOBILE_STORAGE_KEY, this.mobilePersonal);
    }
    this.syncActiveDeviceTheme();
  }

  private writeLocalDevice(key: string, value: DeviceAppearance): void {
    if (Object.keys(value).length === 0) {
      localPrefs.remove(key);
    } else {
      localPrefs.set(key, JSON.stringify(value));
    }
  }

  private syncActiveDeviceTheme(): void {
    const active = this.personal;
    const prefersDark = window.matchMedia('(prefers-color-scheme: dark)').matches;
    this.applyTheme(active.dark ?? prefersDark);
    this.applyEventColors();
    applyMotion(this.motionMode);
    this.applyAppearance();
  }

  private persistCurrentDevice(): void {
    const device = this.activeDevice;
    const current = device === 'mobile' ? this.mobilePersonal : this.desktopPersonal;
    this.writeLocalDevice(
      device === 'mobile' ? AppearanceService.MOBILE_STORAGE_KEY : AppearanceService.DESKTOP_STORAGE_KEY,
      current
    );
    if (this.canSyncToServer) {
      const payload = Object.keys(current).length > 0 ? current : null;
      this.api.setMyAppearance(device, payload).subscribe({ error: () => undefined });
    }
  }

  // ===== Thème clair / sombre (propre à l'appareil courant) =====

  /** Thème clair ou sombre : classe `dark` sur <html> (styles.css) et couleur de la barre d'état. */
  applyTheme(dark: boolean): void {
    this.dark = dark;
    document.documentElement.classList.toggle('dark', dark);
    document.documentElement.style.removeProperty('background');
    this.updateThemeColor();
  }

  /** Barre d'état du téléphone (application installée) de la couleur du bandeau, selon le thème choisi dans l'application. */
  private updateThemeColor(): void {
    setTimeout(() => {
      const topbar = document.querySelector<HTMLElement>('.top');
      const color = topbar ? getComputedStyle(topbar).backgroundColor : (this.dark ? '#151a23' : '#ffffff');
      const metas = Array.from(document.querySelectorAll<HTMLMetaElement>('meta[name="theme-color"]'));
      metas.slice(1).forEach((m) => m.remove());
      const meta = metas[0] ?? document.head.appendChild(Object.assign(document.createElement('meta'), { name: 'theme-color' }));
      meta.removeAttribute('media');
      meta.content = color && color !== 'rgba(0, 0, 0, 0)' ? color : (this.dark ? '#151a23' : '#ffffff');
    });
  }

  // ===== Apparence (Paramètres › Apparence) : par défaut pour tous, ou choix personnel par appareil =====

  /** Libellés des modes de fermeture des fenêtres (smartphone) */
  readonly closeModeLabels: { [m in UiCloseMode]: string } = {
    both: 'Croix en bas et glissement', cross: 'Croix en bas de l\'écran', swipe: 'Glissement de droite à gauche'
  };

  /** Apparence par défaut, pour tous (définie par un administrateur) */
  appearanceDefaults: Appearance = { density: 'compact', closeMode: 'both',
    fontScale: 100, detailNav: 'top', detailSwipe: false, subNav: 'tabs' };

  /** Chacun peut choisir son apparence (activé par défaut pour gérer un thème ordinateur et un thème smartphone par utilisateur) */
  uiUserChoice = true;

  /** Préférences personnelles de l'appareil courant. */
  get personalAppearance(): DeviceAppearance {
    return this.isMobile ? this.mobilePersonal : this.desktopPersonal;
  }

  /** Administrateurs ou tout utilisateur autorisé (activé par défaut). */
  get canChooseAppearance(): boolean {
    return this.adminAccount || this.uiUserChoice;
  }

  /** Choix personnel pris en compte pour l'appareil courant. */
  private get personal(): DeviceAppearance {
    return this.canChooseAppearance ? this.personalAppearance : { dark: this.personalAppearance.dark };
  }

  /** Mode du thème : clair, sombre, ou « auto » (suit le réglage du système) ; propre à l'appareil courant. */
  get darkMode(): 'light' | 'dark' | 'auto' {
    const d = this.personalAppearance.dark;
    return d === undefined || d === null ? 'auto' : d ? 'dark' : 'light';
  }

  /** Menu du compte › Thème : Clair / Sombre / Auto, enregistré pour le type d'appareil courant. */
  setDarkMode(mode: 'light' | 'dark' | 'auto'): void {
    const current = { ...this.personalAppearance };
    if (mode === 'auto') {
      delete current.dark;
    } else {
      current.dark = mode === 'dark';
    }
    if (this.isMobile) {
      this.mobilePersonal = current;
    } else {
      this.desktopPersonal = current;
    }
    this.applyTheme(current.dark ?? window.matchMedia('(prefers-color-scheme: dark)').matches);
    this.persistCurrentDevice();
  }

  /**
   * Couleurs des événements (pastilles, bandes, barres du Gantt, cartes, Accueil…) : affichées par défaut ; retirées,
   * elles prennent les gris du thème. Propre à l'appareil courant et, comme le thème, toujours au choix de chacun.
   */
  get eventColors(): boolean {
    return this.personalAppearance.eventColors !== false;
  }

  /** Interrupteur « Couleurs des événements » (menu du compte, Paramètres › Apparence), enregistré pour l'appareil courant. */
  setEventColors(on: boolean): void {
    const current = { ...this.personalAppearance };
    if (on) {
      delete current.eventColors;
    } else {
      current.eventColors = false;
    }
    if (this.isMobile) {
      this.mobilePersonal = current;
    } else {
      this.desktopPersonal = current;
    }
    this.applyEventColors();
    this.persistCurrentDevice();
  }

  /** Classe `no-event-colors` sur <html> : redesign.css remplace alors `--ev-color` / `--ev-soft` par les gris du thème. */
  private applyEventColors(): void {
    document.documentElement.classList.toggle('no-event-colors', !this.eventColors);
  }

  /**
   * Animations : « on » les joue toujours (réglage de départ, sur ordinateur comme sur smartphone), « auto » suit le
   * réglage du système (« réduire les animations »), « reduced » les réduit toujours. Propre à l'appareil courant et,
   * comme le thème, toujours au choix de chacun.
   */
  get motionMode(): MotionMode {
    return motionModeOf(this.personalAppearance);
  }

  /**
   * Paramètres › Apparence › Animations : appliqué aussitôt (classe sur <html>, `utils/motion.ts`) et enregistré pour
   * le type d'appareil courant — « Automatique » dans `motionAuto`, les deux autres dans `motion`.
   */
  setMotionMode(mode: MotionMode): void {
    const { motion: _choice, motionAuto: _auto, ...rest } = this.personalAppearance;
    const current: DeviceAppearance = mode === 'auto' ? { ...rest, motionAuto: true } : { ...rest, motion: mode };
    if (this.isMobile) {
      this.mobilePersonal = current;
    } else {
      this.desktopPersonal = current;
    }
    applyMotion(mode);
    this.persistCurrentDevice();
  }

  /** Compact (défaut) ou confort (plus d'espace autour des éléments) */
  get uiDensity(): UiDensity {
    return this.personal.density ?? this.appearanceDefaults.density;
  }

  /** Smartphone : fermeture des fenêtres par la croix du bas, le glissement de droite à gauche, ou les deux */
  get closeMode(): UiCloseMode {
    return (this.isMobile ? this.personal.closeMode : undefined) ?? this.appearanceDefaults.closeMode;
  }

  /** Taille du texte (% de la taille normale), propre à l'appareil courant */
  get fontScale(): number {
    const value = this.personal.fontScale ?? this.appearanceDefaults.fontScale;
    return FONT_SCALES.includes(value) ? value : 100;
  }

  /** Fiches : disposition des flèches précédent / suivant */
  get detailNav(): UiDetailNav {
    return this.personal.detailNav ?? this.appearanceDefaults.detailNav;
  }

  /** Fiches : glissement gauche / droite pour passer d'un élément à l'autre (smartphone) */
  get detailSwipe(): boolean {
    return (this.isMobile ? this.personal.detailSwipe : undefined) ?? this.appearanceDefaults.detailSwipe;
  }

  /** Smartphone : onglets d'une rubrique en barre défilante (par défaut) ou en menu ☰ (choix de chacun) */
  get subNav(): UiSubNav {
    return (this.isMobile ? this.personal.subNav : undefined) ?? this.appearanceDefaults.subNav;
  }

  /** Boutons A− / A+ : taille précédente ou suivante de la liste FONT_SCALES */
  stepFontScale(delta: -1 | 1): void {
    const next = FONT_SCALES[FONT_SCALES.indexOf(this.fontScale) + delta];
    if (next) {
      this.setPersonalAppearance({ fontScale: next });
    }
  }

  get canDecreaseFont(): boolean {
    return FONT_SCALES.indexOf(this.fontScale) > 0;
  }

  get canIncreaseFont(): boolean {
    return FONT_SCALES.indexOf(this.fontScale) < FONT_SCALES.length - 1;
  }

  /** L'apparence affichée sur cet appareil diffère de l'apparence par défaut */
  get appearanceIsPersonal(): boolean {
    const d = this.appearanceDefaults;
    const baseDiff = this.uiDensity !== d.density || this.fontScale !== d.fontScale || this.detailNav !== d.detailNav;
    if (!this.isMobile) {
      return baseDiff;
    }
    return baseDiff || this.closeMode !== d.closeMode || this.detailSwipe !== d.detailSwipe || this.subNav !== d.subNav;
  }

  /**
   * Galerie photos : taille des vignettes choisie par la personne pour cet appareil, null tant qu'elle suit la taille
   * par défaut. Comme le thème clair / sombre, ce choix reste personnel même quand l'apparence est imposée à tous.
   */
  get photoSize(): PhotoSize | null {
    const size = this.personalAppearance.photoSize;
    return size && PHOTO_SIZES.includes(size) ? size : null;
  }

  /** Écran Photos : enregistre la taille des vignettes pour l'appareil courant (null : retour à la taille par défaut). */
  setPhotoSize(size: PhotoSize | null): void {
    const current = { ...this.personalAppearance };
    if (size) {
      current.photoSize = size;
    } else {
      delete current.photoSize;
    }
    if (this.isMobile) {
      this.mobilePersonal = current;
    } else {
      this.desktopPersonal = current;
    }
    this.persistCurrentDevice();
  }

  /**
   * Accueil : disposition des blocs choisie pour l'appareil courant (deux listes d'identifiants, `utils/home-layout.ts`),
   * telle qu'elle est gardée — à normaliser avant emploi ; absente : disposition d'origine. Comme le thème, ce choix
   * reste personnel même quand l'apparence est imposée à tous.
   */
  get homeLayout(): unknown {
    return this.left ? undefined : this.personalAppearance.homeLayout;
  }

  /**
   * Accueil : nombre de lignes choisi pour les blocs de l'appareil courant (identifiant → nombre,
   * `utils/home-layout.ts`), tel qu'il est gardé — à normaliser avant emploi ; absent : nombres d'origine. Personnel
   * comme la disposition.
   */
  get homeRows(): unknown {
    return this.left ? undefined : this.personalAppearance.homeRows;
  }

  /** Accueil : enregistre la disposition des blocs pour l'appareil courant (`undefined` : retour à celle d'origine). */
  setHomeLayout(layout: string[][] | undefined, failed: (e: HttpErrorResponse) => void): void {
    this.setHome({ homeLayout: layout ?? null }, failed);
  }

  /** Accueil : enregistre le nombre de lignes des blocs pour l'appareil courant (`undefined` : retour aux nombres d'origine). */
  setHomeRows(rows: { [block: string]: number } | undefined, failed: (e: HttpErrorResponse) => void): void {
    this.setHome({ homeRows: rows ?? null }, failed);
  }

  /** Accueil, « Rétablir la disposition » : disposition et nombres de lignes d'origine, en un seul enregistrement. */
  resetHome(failed: (e: HttpErrorResponse) => void): void {
    this.setHome({ homeLayout: null, homeRows: null }, failed);
  }

  /**
   * Accueil : enregistre, pour l'appareil courant, les champs cités (null : retiré). À la différence des autres
   * réglages, un refus du serveur n'est pas ignoré : la valeur précédente de ces champs — eux seuls, les autres
   * préférences ont pu changer entre-temps — est remise et `failed` est appelé (message habituel de l'application).
   * En « Vue comme une personne », comme le thème, le choix n'est gardé que dans le navigateur.
   */
  private setHome(change: { homeLayout?: string[][] | null; homeRows?: { [block: string]: number } | null },
                  failed: (e: HttpErrorResponse) => void): void {
    if (this.left) {
      return;
    }
    const device = this.activeDevice;
    const before = this.personalAppearance;
    const previous: typeof change = {};
    if ('homeLayout' in change) {
      previous.homeLayout = before.homeLayout ?? null;
    }
    if ('homeRows' in change) {
      previous.homeRows = before.homeRows ?? null;
    }
    const apply = (values: typeof change): DeviceAppearance => {
      const current = { ...(device === 'mobile' ? this.mobilePersonal : this.desktopPersonal) };
      if (values.homeLayout) {
        current.homeLayout = values.homeLayout;
      } else if ('homeLayout' in values) {
        delete current.homeLayout;
      }
      if (values.homeRows) {
        current.homeRows = values.homeRows;
      } else if ('homeRows' in values) {
        delete current.homeRows;
      }
      if (device === 'mobile') {
        this.mobilePersonal = current;
      } else {
        this.desktopPersonal = current;
      }
      this.writeLocalDevice(device === 'mobile' ? AppearanceService.MOBILE_STORAGE_KEY : AppearanceService.DESKTOP_STORAGE_KEY, current);
      return current;
    };
    const current = apply(change);
    if (this.canSyncToServer) {
      this.api.setMyAppearance(device, Object.keys(current).length > 0 ? current : null).subscribe({
        error: (e: HttpErrorResponse) => {
          apply(previous);
          failed(e);
        }
      });
    }
  }

  // ===== Menu latéral rangé par la personne (ordinateur seulement ; calcul : NavService, utils/nav-personal.ts) =====

  /** Le compte affiché est en train de changer : le menu rangé et les blocs du compte quitté ne sont plus appliqués ({@link leaveAccount}) */
  private left = false;

  /** Organisation personnelle du menu de l'ordinateur ; absente tant que la personne suit celle des administrateurs. */
  get navLayout(): DeviceAppearance['navLayout'] {
    return this.left ? undefined : this.desktopPersonal.navLayout;
  }

  /** Le menu peut être rangé ici : sur ordinateur, compte connu, hors « Vue comme un utilisateur » (lecture seule). */
  get canArrangeNav(): boolean {
    return this.canSyncToServer && !this.isMobile && !this.left;
  }

  /**
   * Le compte affiché change (autre compte de l'appareil, ajout d'un compte, déconnexion) : ce que le compte quitté a
   * rangé pour lui — son menu, les blocs de son Accueil et leur taille — n'est plus appliqué, et sa copie dans le navigateur est
   * retirée (ordinateur et smartphone) : le compte suivant ne doit pas le voir, même le temps que le serveur réponde ou
   * que la page se recharge. Rien n'est écrit sur le serveur, et plus rien ne lui est envoyé d'ici là ; les préférences
   * du compte affiché ensuite arrivent avec GET /api/me ({@link loadUserAppearances}). Appelé par
   * `AppStateService.leaveAccount`, qui fait aussi oublier les favoris.
   */
  leaveAccount(): void {
    this.left = true;
    this.canSyncToServer = false;
    const { navLayout: _menu, homeLayout: _blocks, homeRows: _rows, ...desktop } = this.desktopPersonal;
    this.writeLocalDevice(AppearanceService.DESKTOP_STORAGE_KEY, desktop);
    const { homeLayout: _phoneBlocks, homeRows: _phoneRows, ...mobile } = this.mobilePersonal;
    this.writeLocalDevice(AppearanceService.MOBILE_STORAGE_KEY, mobile);
  }

  /**
   * Enregistre l'organisation personnelle du menu de l'ordinateur (null : la retire, « Rétablir mon menu »). Appliquée
   * tout de suite ; si le serveur la refuse, l'organisation précédente est remise et `failed` reçoit l'erreur.
   */
  setNavLayout(layout: DeviceAppearance['navLayout'] | null, failed: (error: unknown) => void): void {
    const before = this.desktopPersonal;
    const { navLayout: _old, ...rest } = before;
    this.desktopPersonal = layout ? { ...rest, navLayout: layout } : rest;
    this.writeLocalDevice(AppearanceService.DESKTOP_STORAGE_KEY, this.desktopPersonal);
    const sent = this.desktopPersonal;
    this.api.setMyAppearance('desktop', Object.keys(sent).length > 0 ? sent : null).subscribe({
      error: (error) => {
        // Les autres préférences ont pu changer entre-temps : seul le menu revient en arrière
        const { navLayout: _refused, ...current } = this.desktopPersonal;
        this.desktopPersonal = before.navLayout ? { ...current, navLayout: before.navLayout } : current;
        this.writeLocalDevice(AppearanceService.DESKTOP_STORAGE_KEY, this.desktopPersonal);
        failed(error);
      }
    });
  }

  /** Réinitialise uniquement le thème de l'appareil courant (ordinateur ou smartphone) ; la taille des vignettes se règle dans Photos ; les couleurs des événements, les animations, la disposition de l'Accueil, la taille de ses blocs et le menu rangé gardent leur réglage. */
  forgetPersonalAppearance(): void {
    const keepDark = this.personalAppearance.dark;
    const reset: DeviceAppearance = keepDark !== undefined ? { dark: keepDark } : {};
    if (this.personalAppearance.photoSize) {
      reset.photoSize = this.personalAppearance.photoSize;
    }
    if (this.personalAppearance.eventColors === false) {
      reset.eventColors = false;
    }
    if (this.personalAppearance.motion) {
      reset.motion = this.personalAppearance.motion;
    }
    if (this.personalAppearance.motionAuto) {
      reset.motionAuto = this.personalAppearance.motionAuto;
    }
    if (this.personalAppearance.homeLayout) {
      reset.homeLayout = this.personalAppearance.homeLayout;
    }
    if (this.personalAppearance.homeRows) {
      reset.homeRows = this.personalAppearance.homeRows;
    }
    if (this.personalAppearance.navLayout) {
      reset.navLayout = this.personalAppearance.navLayout;
    }
    if (this.isMobile) {
      this.mobilePersonal = reset;
    } else {
      this.desktopPersonal = reset;
    }
    this.persistCurrentDevice();
  }

  /** Paramètres › Apparence : modifie et enregistre uniquement le thème de l'appareil courant (ordinateur ou smartphone). */
  setPersonalAppearance(change: Partial<Appearance>): void {
    if (this.isMobile) {
      this.mobilePersonal = { ...this.mobilePersonal, ...change };
    } else {
      const { closeMode: _c, detailSwipe: _s, subNav: _n, ...desktopChange } = change;
      this.desktopPersonal = { ...this.desktopPersonal, ...desktopChange };
    }
    this.persistCurrentDevice();
    this.applyAppearance();
  }

  /** Classe `android-app` sur <html>, taille du texte (`--font-scale`) et couleur de la barre d'état du téléphone. */
  applyAppearance(): void {
    const root = document.documentElement.classList;
    root.toggle('android-app', isAndroidApp());
    document.documentElement.style.setProperty('--font-scale', String(this.fontScale / 100));
    this.updateThemeColor();
  }
}
