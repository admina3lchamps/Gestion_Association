import { Injectable } from '@angular/core';
import { skip } from 'rxjs';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { MyTasks } from '../models/planning.models';
import { todayIso } from '../utils/dates';

/**
 * « Mes tâches » (injecté sous le nom `myTasks`) : tâches non terminées dont la personne connectée est responsable
 * (GET /api/me/tasks) et membre de l'association relié à son compte (deviné d'après son nom, ou fixé par un administrateur).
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

  /** Relit « Mes tâches » sans rouvrir la fenêtre d'ouverture ; seule la dernière réponse demandée s'applique. */
  private refreshMyTasks(): void {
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
   * avec les tâches non terminées dont l'utilisateur est responsable (désactivable par un administrateur).
   */
  data?: MyTasks;
  /** Fenêtre « Mes tâches » ouverte */
  showMyTasks = false;
  /** « Mes tâches » reçu et pas encore présenté (attend la fin des messages du bureau) */
  private myTasksChecked = false;
  /** Lien direct vers un écran (ex. depuis le mail récapitulatif) : pas de fenêtre « Mes tâches » au démarrage */
  skipStartupWindow = false;

  /** GET /api/me/tasks au démarrage ; la fenêtre s'affiche après les messages du bureau. */
  loadMyTasks(): void {
    this.api.getMyTasks().subscribe({
      next: (mine) => {
        // Une relecture partie avant cette demande ne remplacera pas sa réponse
        this.refreshRequest++;
        this.data = mine;
        this.myTasksChecked = true;
        this.maybeShowMyTasks();
      },
      error: (e) => console.error(e)
    });
  }

  /**
   * Une seule fois par ouverture de l'application, quand les messages du bureau ont été lus :
   * s'il reste des tâches non terminées.
   */
  maybeShowMyTasks(): void {
    const mine = this.data;
    if (!this.myTasksChecked || !this.messagesDone || !mine || this.showMyTasks) {
      return;
    }
    this.myTasksChecked = false;
    // Application ouverte par un lien direct (DeepLinkService) : l'écran demandé n'est pas recouvert
    if (this.skipStartupWindow) {
      return;
    }
    // Réglage des administrateurs (Administration › Accès et affichage) : fenêtre d'ouverture désactivable
    if (mine.startupWindow !== false && mine.tasks.length > 0) {
      this.showMyTasks = true;
    }
  }

  /** Nombre de ses tâches en retard (fenêtre « Mes tâches »). */
  get myLateTaskCount(): number {
    const today = todayIso();
    return this.data?.tasks.filter((t) => !!t.taskDate && t.taskDate < today).length ?? 0;
  }

  /** Liste « Mes tâches » relue et présentée de nouveau, sauf s'il ne reste plus aucune tâche. */
  returnToMyTasks(): void {
    this.api.getMyTasks().subscribe({
      next: (mine) => {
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
