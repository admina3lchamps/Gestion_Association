/**
 * Application Android (WebView) : tout ce qui la reconnaît ou lui parle passe par ce fichier.
 *
 * L'application s'annonce par son agent utilisateur (`OrgAppAndroid/<version>`), ajoute un pont à la page
 * (`window.OrgAndroid`) et la prévient par des événements (`org:resume`, `org:notifications`).
 *
 * Les méthodes de notification du pont n'existent qu'à partir de la version 1.2 de l'application : elles sont donc
 * toutes facultatives.
 */
export interface AndroidBridge {
  /** « granted » (autorisées), « denied » (refusées) ou « prompt » (jamais demandé) */
  notificationsStatus?(): string;
  /** Demande l'autorisation Android ; la réponse arrive par l'événement « notifications » ({@link onAndroidEvent}) */
  requestNotifications?(): void;
  /** Ouvre les réglages Android des notifications de l'application */
  openNotificationSettings?(): void;
  /** Jeton propre à cet appareil (vide hors de l'application de l'association) */
  deviceToken?(): string;
  /** Nom de l'appareil (« Pixel 8 ») */
  deviceLabel?(): string;
  /** Interroge le serveur tout de suite, sans attendre le prochain passage en arrière-plan */
  checkNotificationsNow?(): void;
  /** Vrai si cette version de l'application reçoit les notifications immédiatement (push), à partir de la 1.3 */
  pushSupported?(): boolean;
}

/** Événements envoyés à la page par l'application : retour au premier plan, autorisation des notifications changée. */
export type AndroidEvent = 'resume' | 'notifications';

/** Agent utilisateur de la WebView : nom de l'application suivi de sa version. */
const ANDROID_AGENT = /OrgAppAndroid\/([\d.]*)/i;

/** Pont ajouté à la page par l'application. */
function androidBridge(): AndroidBridge | undefined {
  if (typeof window === 'undefined') {
    return undefined;
  }
  return (window as unknown as { OrgAndroid?: AndroidBridge }).OrgAndroid;
}

/** Pont de l'application Android si elle gère les notifications, sinon `undefined` (navigateur, ancienne version). */
export function androidNotificationBridge(): AndroidBridge | undefined {
  const bridge = androidBridge();
  return bridge && typeof bridge.notificationsStatus === 'function' && typeof bridge.deviceToken === 'function' ? bridge : undefined;
}

/** Vrai lorsque la page tourne dans l'application Android (WebView). */
export function isAndroidApp(): boolean {
  if (typeof window === 'undefined') {
    return false;
  }
  return !!androidBridge() || ANDROID_AGENT.test(navigator.userAgent || '');
}

/** Version de l'application Android installée (lue dans l'agent utilisateur de sa WebView), sinon vide. */
export function androidAppVersion(): string {
  return typeof navigator === 'undefined' ? '' : (ANDROID_AGENT.exec(navigator.userAgent || '')?.[1] ?? '');
}

/** Écoute un événement de l'application Android (`org:<nom>`). */
export function onAndroidEvent(name: AndroidEvent, handler: () => void): void {
  window.addEventListener(`org:${name}`, () => handler());
}
