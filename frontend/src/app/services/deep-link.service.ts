import { Injectable } from '@angular/core';
import { take } from 'rxjs';
import { AppStateService, TabId } from './app-state.service';
import { NavService } from './nav.service';
import { DetailService } from './detail.service';
import { MyTasksService } from './my-tasks.service';
import { PollsService } from './polls.service';
import { ChatService } from './chat.service';
import { PhotosService } from './photos.service';

/** Écran demandé : un onglet, la fenêtre « Messages » ou la fiche d'une tâche. */
type Screen = TabId | 'messages' | 'tache' | 'emails' | 'chat' | 'photos';

/**
 * Paramètre « ouvrir » de l'adresse → écran. Noms français utilisés par les liens du mail récapitulatif
 * (backend : MailDigestService.link) ; les identifiants des onglets (members, upcoming…) sont aussi acceptés.
 */
const SCREENS: { [name: string]: Screen } = {
  planning: 'planning', 'a-venir': 'upcoming', 'a-faire': 'todo', presences: 'members', adherents: 'adherents',
  cr: 'cr', notes: 'notes', gym: 'gym', stocks: 'stocks', sondages: 'polls', polls: 'polls',
  evenements: 'events', administratif: 'admin', historique: 'history', messages: 'messages', tache: 'tache', emails: 'emails',
  messagerie: 'chat', photos: 'photos',
  upcoming: 'upcoming', todo: 'todo', members: 'members', events: 'events', admin: 'admin', history: 'history'
};

/**
 * Lien direct vers un écran : {@code /?ouvrir=presences}, {@code ?ouvrir=a-venir}, {@code ?ouvrir=a-faire},
 * {@code ?ouvrir=cr}, {@code ?ouvrir=messages} (fenêtre Messages), {@code ?ouvrir=tache&id=123} (fiche de la tâche),
 * {@code ?ouvrir=emails} (Paramètres › E-mails), {@code ?ouvrir=messagerie&id=4} (conversation de la messagerie),
 * {@code ?ouvrir=photos&id=12} (photo de la galerie)…
 *
 * Fonctionnement (appelé une fois au démarrage par AppComponent.ngOnInit) :
 *  1. les paramètres sont lus puis retirés aussitôt de l'adresse (history.replaceState) : « Actualiser » ne rouvre pas
 *     l'écran ; « continue », ajouté par Spring Security au retour de la connexion Microsoft, est retiré aussi ;
 *  2. la fenêtre « Mes tâches » du démarrage n'est pas affichée (elle recouvrirait l'écran demandé) ;
 *  3. on attend l'utilisateur (/api/me), les paramètres (onglets masqués) et les données (/api/dashboard) ;
 *  4. l'écran est ouvert comme un clic : onglet (disposition Onglets) ou icône du launcher (disposition Launcher,
 *     « retour » revient au launcher). Écran non autorisé ou masqué, tâche introuvable : rien de plus (Planning ou
 *     launcher affiché, avec un message si l'onglet est masqué ou réservé).
 *
 * Connexion : un lien ouvert sans être connecté passe par Microsoft ; Spring Security mémorise la page demandée
 * (avec ses paramètres) et y revient après la connexion (voir MailDigestLinksTests côté serveur). Application installée
 * déjà ouverte : le lien recharge la page, donc ce service s'exécute à nouveau.
 */
@Injectable({ providedIn: 'root' })
export class DeepLinkService {
  /** Au-delà (serveur injoignable…), le lien est abandonné */
  private static readonly MAX_WAIT_MS = 30_000;

  constructor(
    private state: AppStateService,
    private nav: NavService,
    private detail: DetailService,
    private myTasks: MyTasksService,
    private polls: PollsService,
    private chat: ChatService,
    private photos: PhotosService
  ) {}

  /**
   * Lit le lien de l'adresse et ouvre l'écran dès que les données sont chargées.
   * @param openTab ouvre un onglet comme un clic (AppComponent : icône du launcher ou onglet)
   */
  start(openTab: (tab: TabId) => boolean): void {
    const link = this.readLink();
    if (!link) {
      return;
    }
    this.myTasks.skipStartupWindow = true;
    const startedAt = Date.now();
    const timer = setInterval(() => {
      if (Date.now() - startedAt > DeepLinkService.MAX_WAIT_MS) {
        clearInterval(timer);
      } else if (this.ready()) {
        clearInterval(timer);
        this.open(link.screen, link.id, openTab);
      }
    }, 100);
  }

  /** Paramètres « ouvrir » et « id » de l'adresse (retirés de l'adresse) ; null s'il n'y a pas de lien. */
  private readLink(): { screen?: Screen; id?: number } | null {
    const url = new URL(window.location.href);
    const name = url.searchParams.get('ouvrir');
    if (name === null) {
      return null;
    }
    const id = Number(url.searchParams.get('id'));
    for (const param of ['ouvrir', 'id', 'continue']) {
      url.searchParams.delete(param);
    }
    history.replaceState(history.state, '', url.pathname + url.search + url.hash);
    return { screen: SCREENS[name.trim().toLowerCase()], id: Number.isInteger(id) && id > 0 ? id : undefined };
  }

  /** Utilisateur, paramètres, saisons et données reçus. */
  private ready(): boolean {
    return !!this.state.me && this.state.settingsLoaded && this.state.seasons.length > 0 && !!this.state.dashboard;
  }

  private open(screen: Screen | undefined, id: number | undefined, openTab: (tab: TabId) => boolean): void {
    if (screen === 'messages') {
      this.nav.go('comms', 'messages');
    } else if (screen === 'chat') {
      // Messagerie désactivée (ou « Vue comme ») : la rubrique Échanges s'ouvre sur sa première sous-rubrique
      this.nav.go('comms', 'chat');
      if (id !== undefined && this.chat.enabled) {
        this.chat.open(id);
      }
    } else if (screen === 'photos') {
      // Galerie (sa première sous-rubrique visible si Photos est masquée) ; avec un identifiant, la photo s'ouvre par-dessus
      this.nav.go('comms', 'photos');
      if (id !== undefined) {
        this.photos.openById(id);
      }
    } else if (screen === 'emails') {
      this.openEmailSettings();
    } else if (screen === 'tache') {
      if (id !== undefined) {
        this.openTask(id, openTab, false);
      }
    } else if (screen && openTab(screen)) {
      if (screen === 'polls' && id !== undefined) {
        this.polls.focusPoll(id);
      }
    } else if (screen) {
      // Onglet masqué ou réservé (Paramètres › Onglets, profil affiché) : le lien est signalé plutôt qu'ignoré
      this.state.showToast(`Le lien ouvre « ${this.nav.labelOfTab(screen) ?? this.state.tabLabels[screen] ?? screen} », qui n'est pas disponible pour votre profil`);
    }
  }

  /** Lien « Gérer mes e-mails » du récapitulatif : Paramètres › Notifications. */
  private openEmailSettings(): void {
    this.nav.go('settings', 'notifications');
  }

  /**
   * Fiche de la tâche, au-dessus du Planning. Tâche absente de la saison affichée (autre saison choisie) : la saison en
   * cours est chargée, puis un nouvel essai est fait.
   */
  private openTask(id: number, openTab: (tab: TabId) => boolean, retried: boolean): void {
    const task = this.state.dashboard?.tasks.find((t) => t.id === id);
    if (task) {
      openTab('planning');
      this.detail.openTaskDetail(task);
      return;
    }
    const current = this.state.seasons.find((s) => s.current);
    if (!retried && current && current.id !== this.state.dashboard?.season?.id) {
      this.state.dashboardLoaded.pipe(take(1)).subscribe(() => this.openTask(id, openTab, true));
      this.state.selectSeason(current);
    }
  }
}
