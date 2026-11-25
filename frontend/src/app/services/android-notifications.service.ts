import { Injectable, NgZone } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { PushPreferences } from '../models/planning.models';
import { AndroidBridge, androidNotificationBridge, onAndroidEvent } from '../utils/android';
import { localPrefs } from '../utils/storage';

/**
 * Notifications de l'application Android (Paramètres › Notifications, visible uniquement dans l'application) :
 * autorisation Android, enregistrement de l'appareil auprès du serveur et choix des types de notification.
 * Le serveur prévient ensuite l'appareil par un signal « push » ; l'application vient alors chercher ses notifications
 * avec le jeton de l'appareil (sans push : interrogation périodique en arrière-plan).
 * L'appareil reçoit les notifications de tous les comptes ouverts sur lui (menu du compte), quel que soit le compte
 * affiché ; il est enregistré de nouveau à chaque ouverture et à chaque changement de compte, pour que le serveur
 * connaisse le compte affiché.
 */
@Injectable({ providedIn: 'root' })
export class AndroidNotificationsService {
  /** L'appareil a été retiré volontairement : il n'est pas réenregistré au prochain démarrage */
  private static readonly OPT_OUT_KEY = 'push.optOut';

  private readonly bridge?: AndroidBridge = androidNotificationBridge();
  /** Autorisation Android : « granted », « denied » ou « prompt » */
  status = 'prompt';
  preferences?: PushPreferences;
  /** Cet appareil est enregistré auprès du serveur */
  registered = false;
  busy = false;
  /** L'écouteur de la réponse à la demande d'autorisation Android n'est installé qu'une fois */
  private listening = false;

  constructor(
    private api: PlanningApiService,
    private state: AppStateService,
    private zone: NgZone
  ) {}

  /** Cette version de l'application sait recevoir les notifications immédiatement (push). */
  get pushSupported(): boolean {
    return this.bridge?.pushSupported?.() === true;
  }

  private get optedOut(): boolean {
    return localPrefs.get(AndroidNotificationsService.OPT_OUT_KEY) === '1';
  }

  /**
   * Au démarrage, une fois la personne connue, puis après chaque changement de compte sans rechargement de la page :
   * demande l'autorisation Android si elle n'a jamais été demandée, puis enregistre l'appareil pour le compte affiché
   * (sauf s'il a été retiré volontairement, ou en « Vue comme une autre personne »).
   */
  start(): void {
    if (!this.bridge || !this.state.me || this.state.me.viewAsUser) {
      return;
    }
    this.listen();
    this.refreshStatus();
    if (!this.optedOut && this.status === 'granted') {
      this.register(false);
      return;
    }
    if (this.preferences) {
      // Changement de compte sans enregistrement : les réglages affichés deviennent ceux du compte désormais connecté
      this.loadPreferences();
    }
    if (!this.optedOut && this.status === 'prompt') {
      this.bridge.requestNotifications?.();
    }
  }

  /** Réponse à la demande d'autorisation Android : l'appareil est enregistré pour le compte alors affiché. */
  private listen(): void {
    if (this.listening) {
      return;
    }
    this.listening = true;
    onAndroidEvent('notifications', () => this.zone.run(() => {
      this.refreshStatus();
      if (this.status === 'granted' && !this.optedOut && this.state.me && !this.state.me.viewAsUser) {
        this.register(false);
      }
    }));
  }

  refreshStatus(): void {
    this.status = this.bridge?.notificationsStatus?.() ?? 'prompt';
  }

  /** Paramètres › Notifications : réglages lus à l'ouverture de la rubrique. */
  loadPreferences(): void {
    if (!this.bridge) {
      return;
    }
    this.refreshStatus();
    this.api.getPushPreferences().subscribe({
      next: (p) => (this.preferences = p),
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** Bouton « Autoriser les notifications » : demande Android, ou réglages du téléphone si elle a déjà été refusée. */
  authorize(): void {
    if (this.status === 'denied') {
      this.bridge?.openNotificationSettings?.();
    } else {
      this.bridge?.requestNotifications?.();
    }
  }

  /** Enregistre cet appareil : il recevra les notifications de la personne connectée et des autres comptes ouverts sur lui. */
  register(showToast = true): void {
    const token = this.bridge?.deviceToken?.() ?? '';
    if (!token) {
      return;
    }
    localPrefs.remove(AndroidNotificationsService.OPT_OUT_KEY);
    this.busy = true;
    this.api.registerPushDevice(token, this.bridge?.deviceLabel?.() ?? '').subscribe({
      next: (p) => {
        this.busy = false;
        this.preferences = p;
        this.registered = true;
        this.bridge?.checkNotificationsNow?.();
        if (showToast) {
          this.state.showToast('Notifications activées sur cet appareil');
        }
      },
      error: (e: HttpErrorResponse) => {
        this.busy = false;
        if (showToast) {
          this.state.onWriteError(e);
        }
      }
    });
  }

  /** Retire cet appareil : plus aucune notification, pour aucun de ses comptes, jusqu'à sa réactivation dans les paramètres. */
  unregister(): void {
    const token = this.bridge?.deviceToken?.() ?? '';
    if (!token) {
      return;
    }
    localPrefs.set(AndroidNotificationsService.OPT_OUT_KEY, '1');
    this.busy = true;
    this.api.unregisterPushDevice(token).subscribe({
      next: (p) => {
        this.busy = false;
        this.preferences = p;
        this.registered = false;
        this.state.showToast('Notifications désactivées sur cet appareil');
      },
      error: (e: HttpErrorResponse) => {
        this.busy = false;
        this.state.onWriteError(e);
      }
    });
  }

  /** Active ou désactive un type de notification (pour tous les appareils de la personne). */
  setKind(id: string, enabled: boolean): void {
    if (!this.preferences) {
      return;
    }
    const disabled = this.preferences.kinds.filter((k) => (k.id === id ? !enabled : !k.enabled)).map((k) => k.id);
    this.api.updatePushPreferences(disabled).subscribe({
      next: (p) => (this.preferences = p),
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }
}
