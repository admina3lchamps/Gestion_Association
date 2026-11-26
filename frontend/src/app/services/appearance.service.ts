import { Injectable } from '@angular/core';
import { DeviceAppearance, PhotoSize, UiCloseMode, UiDensity, UiDetailNav, UiSubNav } from '../models/planning.models';
import { PlanningApiService } from './planning-api.service';
import { isAndroidApp } from '../utils/android';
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

  /** Réinitialise uniquement le thème de l'appareil courant (ordinateur ou smartphone) ; la taille des vignettes se règle dans Photos. */
  forgetPersonalAppearance(): void {
    const keepDark = this.personalAppearance.dark;
    const reset: DeviceAppearance = keepDark !== undefined ? { dark: keepDark } : {};
    if (this.personalAppearance.photoSize) {
      reset.photoSize = this.personalAppearance.photoSize;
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
