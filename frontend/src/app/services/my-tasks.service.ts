import { Injectable } from '@angular/core';
import { Subject, skip } from 'rxjs';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { MyTasks } from '../models/planning.models';
import { todayIso } from '../utils/dates';

/**
 * « Mes tâches » (injecté sous le nom `myTasks`) : tâches non terminées dont la personne connectée est responsable
 * (GET /api/me/tasks) et membre de l'association relié à son compte par un administrateur (jamais deviné d'après un nom).
 *  - fenêtre affichée à l'ouverture de l'application, après les messages du bureau (MyTasksDialogComponent) ;
 *  - membre relié (myMemberName) : case « Mes tâches » des onglets Planning, À venir et À faire.
 * L'ouverture d'une tâche depuis la fenêtre (et le retour à la liste) est gérée par DetailService.openMyTask.
 */
@Injectable({ providedIn: 'root' })
export class MyTasksService {
  /** Case « Mes tâches » : uniquement ses propres tâches (décochée à chaque arrivée sur un écran) */
  onlyMine = false;

  setOnlyMine(value: boolean): void {
    this.onlyMine = value;
  }

  /** Messages du bureau de l'ouverture présentés (ou absents) : « Mes tâches » peut s'afficher (voir MessagesService) */
  messagesDone = false;

  constructor(
    private api: PlanningApiService,
    private state: AppStateService
  ) {
    // Après chaque modification (le tableau de bord est relu) : pastille du menu, cloche et « Mes tâches » de
    // l'Accueil suivent. Le premier chargement est celui du démarrage, où « Mes tâches » est demandé à part.
    state.dashboardLoaded.pipe(skip(1)).subscribe(() => this.refreshMyTasks());
  }

  private refreshRequest = 0;
  private profile = 0;

  /** Une réponse encore en route ne doit ni rétablir l'ancien choix ni rouvrir la fenêtre du compte quitté. */
  resetForProfile(): void {
    this.profile++;
    this.refreshRequest++;
    this.data = undefined;
    this.showMyTasks = false;
    this.myTasksChecked = false;
    this.myTasksFailed = false;
    this.savingStartup = false;
  }

  /** Relit « Mes tâches » sans rouvrir la fenêtre d'ouverture ; seule la dernière réponse demandée s'applique. */
  refreshMyTasks(): void {
    if (this.state.accountLeft) return;
    const request = ++this.refreshRequest;
    this.api.getMyTasks().subscribe({
      next: (mine) => {
        if (request === this.refreshRequest) {
          this.data = mine;
        }
      },
      error: (e) => console.error(e)
    });
  }

  /** Membre relié au compte (fenêtre « Mes tâches ») */
  get myMemberName(): string | null {
    return this.data?.memberName ?? null;
  }

  /** Responsable = membre relié au compte (sans tenir compte de la casse). */
  isMine(responsible?: string | null): boolean {
    const me = this.myMemberName;
    return !!me && !!responsible && responsible.trim().toLowerCase() === me.toLowerCase();
  }

  /**
   * « Mes tâches » : fenêtre affichée à chaque ouverture de l'application, après les messages du bureau,
   * avec les tâches non terminées dont l'utilisateur est responsable (désactivable par chacun).
   */
  data?: MyTasks;
  savingStartup = false;

  setStartup(input: HTMLInputElement): void {
    const profile = this.profile;
    const enabled = input.checked;
    input.checked = !enabled;
    this.savingStartup = true;
    this.api.setMyTasksStartup(enabled).subscribe({
      next: (mine) => {
        if (profile !== this.profile || this.state.accountLeft) return;
        this.savingStartup = false;
        this.refreshRequest++;
        this.data = mine;
        this.state.showToast(enabled ? 'Fenêtre « Mes tâches à venir » activée' : 'Fenêtre « Mes tâches à venir » désactivée');
      },
      error: (e) => {
        if (profile !== this.profile) return;
        this.savingStartup = false;
        this.state.onWriteError(e);
      }
    });
  }
  /** Fenêtre « Mes tâches » ouverte */
  showMyTasks = false;
  /** « Mes tâches » reçu et pas encore présenté (attend la fin des messages du bureau) */
  private myTasksChecked = false;
  /** Lien direct vers un écran (ex. depuis le mail récapitulatif) : pas de fenêtre « Mes tâches » au démarrage */
  skipStartupWindow = false;
  /** « Mes tâches » n'a pas pu être lu au démarrage : pas de fenêtre */
  private myTasksFailed = false;
  /**
   * Fenêtres d'ouverture décidées : les messages du bureau ont été présentés (ou il n'y en avait pas) et la fenêtre
   * « Mes tâches » est ouverte ou ne le sera pas. L'Accueil attend ce moment pour jouer son message d'accueil
   * (HomeWelcomeComponent), au lieu de le jouer derrière une fenêtre qui arrive. Toute lecture en échec décide aussi ;
   * une lecture restée sans réponse ne décide rien : l'Accueil n'attend que quelques secondes.
   */
  startupDecided = false;
  readonly startupDecidedChange = new Subject<void>();

  /** GET /api/me/tasks au démarrage ; la fenêtre s'affiche après les messages du bureau. */
  loadMyTasks(): void {
    const profile = this.profile;
    this.api.getMyTasks().subscribe({
      next: (mine) => {
        if (profile !== this.profile || this.state.accountLeft) return;
        // Une relecture partie avant cette demande ne remplacera pas sa réponse
        this.refreshRequest++;
        this.data = mine;
        this.myTasksChecked = true;
        this.maybeShowMyTasks();
      },
      error: (e) => {
        if (profile !== this.profile) return;
        console.error(e);
        this.myTasksFailed = true;
        this.maybeShowMyTasks();
      }
    });
  }

  /**
   * Une seule fois par ouverture de l'application, quand les messages du bureau ont été lus :
   * s'il reste des tâches non terminées.
   */
  maybeShowMyTasks(): void {
    const mine = this.data;
    // Lecture de « Mes tâches » en échec ou sans contenu : pas de fenêtre, mais le démarrage est décidé
    if (this.messagesDone && (this.myTasksFailed || (this.myTasksChecked && !mine))) {
      this.decideStartup();
    }
    if (!this.myTasksChecked || !this.messagesDone || !mine || this.showMyTasks) {
      return;
    }
    this.myTasksChecked = false;
    // Application ouverte par un lien direct (DeepLinkService) : l'écran demandé n'est pas recouvert.
    if (!this.skipStartupWindow && mine.startupWindow !== false && mine.tasks.length > 0) {
      this.showMyTasks = true;
    }
    this.decideStartup();
  }

  private decideStartup(): void {
    if (!this.startupDecided) {
      this.startupDecided = true;
      this.startupDecidedChange.next();
    }
  }

  /** Nombre de ses tâches en retard (fenêtre « Mes tâches »). */
  get myLateTaskCount(): number {
    const today = todayIso();
    return this.data?.tasks.filter((t) => !!t.taskDate && t.taskDate < today).length ?? 0;
  }

  /** Liste « Mes tâches » relue et présentée de nouveau, sauf s'il ne reste plus aucune tâche. */
  returnToMyTasks(): void {
    const me = this.state.me;
    this.api.getMyTasks().subscribe({
      next: (mine) => {
        if (this.state.me !== me || this.state.accountLeft) return;
        this.data = mine;
        if (mine.tasks.length > 0) {
          this.showMyTasks = true;
        } else {
          this.state.showToast('Toutes vos tâches sont terminées 🎉');
        }
      },
      error: (e) => console.error(e)
    });
  }
}
