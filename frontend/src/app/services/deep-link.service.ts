import { Injectable } from '@angular/core';
import { take } from 'rxjs';
import { AppStateService, TabId } from './app-state.service';
import { NavService } from './nav.service';
import { DetailService } from './detail.service';
import { MyTasksService } from './my-tasks.service';
import { PollsService } from './polls.service';
import { injectChat, injectPhotos } from '../../modules';
import { TasksService } from './tasks.service';
import { CrService } from './cr.service';

/** Écran demandé : un onglet, la fenêtre « Messages », la fiche d'une tâche ou celle du Jour J d'un événement. */
type Screen = TabId | 'messages' | 'tache' | 'jourj' | 'emails' | 'chat' | 'photos';

/**
 * Paramètre « ouvrir » de l'adresse → écran. Noms français utilisés par les liens du mail récapitulatif
 * (backend : MailDigestService.link) ; les identifiants des onglets (members, upcoming…) sont aussi acceptés.
 */
const SCREENS: { [name: string]: Screen } = {
  planning: 'planning', 'a-venir': 'upcoming', 'a-faire': 'todo', presences: 'members', adherents: 'adherents',
  cr: 'cr', notes: 'notes', gym: 'gym', stocks: 'stocks', sondages: 'polls', polls: 'polls',
  evenements: 'events', administratif: 'admin', historique: 'history', securite: 'security', messages: 'messages', tache: 'tache', emails: 'emails',
  messagerie: 'chat', photos: 'photos', 'jour-j': 'jourj',
  upcoming: 'upcoming', todo: 'todo', members: 'members', events: 'events', admin: 'admin', history: 'history'
};

/**
 * Lien direct vers un écran : {@code /?ouvrir=presences}, {@code ?ouvrir=a-venir}, {@code ?ouvrir=a-faire},
 * {@code ?ouvrir=cr} ({@code &id=} : compte rendu mis en évidence), {@code ?ouvrir=messages} (Échanges › Messages), {@code ?ouvrir=tache&id=123} (fiche de la tâche),
 * {@code ?ouvrir=jour-j&id=5} (fiche du Jour J de l'événement : sa tâche « Jour J », sinon l'événement),
 * {@code ?ouvrir=emails} (Paramètres › Notifications), {@code ?ouvrir=messagerie&id=4} (conversation de la messagerie),
 * {@code ?ouvrir=photos&id=12} (photo de la galerie), {@code ?ouvrir=securite} (alerte des connexions échouées)…
 *
 * Fonctionnement (appelé une fois au démarrage par AppComponent.ngOnInit) :
 *  1. les paramètres sont lus puis retirés aussitôt de l'adresse (history.replaceState) : « Actualiser » ne rouvre pas
 *     l'écran ; « continue », ajouté par Spring Security au retour de la connexion Microsoft, est retiré aussi ;
 *  2. la fenêtre « Mes tâches » du démarrage n'est pas affichée (elle recouvrirait l'écran demandé) ;
 *  3. on attend l'utilisateur (/api/me), les paramètres (onglets masqués) et les données (/api/dashboard) ;
 *  4. l'écran est ouvert comme un clic sur son onglet (`nav.goTab`). Écran non autorisé ou masqué, tâche introuvable :
 *     rien de plus (l'écran déjà affiché reste en place, avec un message si l'onglet est masqué ou réservé).
 *
 * Connexion : un lien ouvert sans être connecté passe par Microsoft ; Spring Security mémorise la page demandée
 * (avec ses paramètres) et y revient après la connexion (voir MailDigestLinksTests côté serveur). Application installée
 * déjà ouverte : le lien recharge la page, donc ce service s'exécute à nouveau.
 */
@Injectable({ providedIn: 'root' })
export class DeepLinkService {
  /** Au-delà (serveur injoignable…), le lien est abandonné */
  private static readonly MAX_WAIT_MS = 30_000;
  private readonly chat = injectChat();
  private readonly photos = injectPhotos();

  constructor(
    private state: AppStateService,
    private nav: NavService,
    private detail: DetailService,
    private myTasks: MyTasksService,
    private polls: PollsService,
    private tasks: TasksService,
    private cr: CrService
  ) {}

  /**
   * Lit le lien de l'adresse et ouvre l'écran dès que les données sont chargées.
   * @param openTab ouvre un onglet comme un clic (AppComponent : `nav.goTab`)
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
    if ((screen === 'chat' && !this.chat) || (screen === 'photos' && !this.photos)) {
      this.state.showToast('Ce lien n’est pas disponible dans cette version');
    } else if (screen === 'messages') {
      this.nav.go('comms', 'messages');
    } else if (screen === 'chat') {
      // Messagerie désactivée (ou « Vue comme ») : la rubrique Échanges s'ouvre sur sa première sous-rubrique
      this.nav.go('comms', 'chat');
      if (id !== undefined && this.chat?.enabled) {
        this.chat.open(id);
      }
    } else if (screen === 'photos') {
      // Galerie (sa première sous-rubrique visible si Photos est masquée) ; avec un identifiant, la photo s'ouvre par-dessus
      this.nav.go('comms', 'photos');
      if (id !== undefined) {
        this.photos?.openById(id);
      }
    } else if (screen === 'emails') {
      this.openEmailSettings();
    } else if (screen === 'tache') {
      if (id !== undefined) {
        this.openTask(id, openTab, false);
      }
    } else if (screen === 'jourj') {
      if (id !== undefined) {
        this.openDayJ(id, openTab, false);
      }
    } else if (screen && openTab(screen)) {
      if (screen === 'polls' && id !== undefined) {
        this.polls.focusPoll(id);
      }
      if (screen === 'cr' && id !== undefined) {
        // Notification « Compte rendu à lire » : le compte rendu est mis en évidence (une fenêtre ne s'ouvre pas sans geste)
        this.cr.focusCr(id);
      }
    } else if (screen) {
      // Onglet masqué ou réservé (Administration › Accès et affichage, profil affiché) : le lien est signalé plutôt qu'ignoré
      this.state.showToast(`Le lien ouvre « ${this.nav.labelOfTab(screen) ?? screen} », qui n'est pas disponible pour votre profil`);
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

  /** Fiche du Jour J d'un événement (notification du Jour J), au-dessus du Planning ; même reprise que {@link openTask}. */
  private openDayJ(eventId: number, openTab: (tab: TabId) => boolean, retried: boolean): void {
    const data = this.state.dashboard;
    const event = data?.events.find((e) => e.id === eventId);
    if (data && event) {
      openTab('planning');
      this.detail.openDayJ({ event, dayJ: data.tasks.filter((t) => t.eventId === eventId && this.tasks.isDayJ(t)) });
      return;
    }
    const current = this.state.seasons.find((s) => s.current);
    if (!retried && current && current.id !== this.state.dashboard?.season?.id) {
      this.state.dashboardLoaded.pipe(take(1)).subscribe(() => this.openDayJ(eventId, openTab, true));
      this.state.selectSeason(current);
    }
  }
}
