import { plural } from '../utils/typography';
import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { MyTasksService } from './my-tasks.service';
import { ActiveMessage, UserMessage } from '../models/planning.models';
import { periodLabel, todayIso } from '../utils/dates';
import { sessionPrefs } from '../utils/storage';

/**
 * Messages du bureau (injecté sous le nom `messages`) :
 *  - messages du jour (GET /api/messages/active) : fenêtre à l'ouverture de l'application (PopupMessageDialogComponent,
 *    un message à la fois, « Ne plus afficher » : POST /api/messages/{id}/dismiss) et message épinglé sous le bandeau ;
 *  - écrans des messages (MessagesPageComponent) : historique personnel (GET/DELETE /api/messages/inbox), gestion des
 *    messages par le bureau (GET/POST/PUT/DELETE /api/messages) et e-mail du bureau (BureauEmailComponent).
 * Quand les messages de l'ouverture ont été présentés, la fenêtre « Mes tâches » peut s'afficher (MyTasksService).
 */
@Injectable({ providedIn: 'root' })
export class MessagesService {
  constructor(
    private api: PlanningApiService,
    private state: AppStateService,
    private myTasks: MyTasksService
  ) {}

  // ===== Messages du jour : fenêtre à l'ouverture et message épinglé =====

  /** Messages affichés aujourd'hui (GET /api/messages/active) */
  activeMessages: ActiveMessage[] = [];
  /** Fenêtre affichée à l'ouverture (un message à la fois) */
  popupMessage?: ActiveMessage;
  /** Case « Ne plus afficher » de la fenêtre du message */
  popupDontShowAgain = false;
  /** Messages restant à présenter à l'ouverture */
  private popupQueue: ActiveMessage[] = [];
  /** Messages déjà présentés pendant cette session du navigateur (sessionStorage) */
  private static readonly SHOWN_MESSAGES_KEY = 'planning.shownMessages';
  /** Messages de l'ouverture traités : « Mes tâches » peut s'afficher */
  private messagesChecked = false;
  /** Historique personnel des messages */
  inboxMessages: ActiveMessage[] = [];
  inboxLoading = false;
  /** Bureau : tous les messages (gestion) */
  managed: UserMessage[] = [];
  /** Message en cours de création ou de modification */
  messageDraft?: UserMessage;
  /** Enregistrement du message en cours : bouton désactivé (pas de double envoi) */
  messageSaving = false;
  /** Longueur maximale d'un message (identique au serveur) */
  readonly maxMessageBody = 4000;

  /** Charge les messages du jour ; à l'ouverture de l'application, présente ceux qui n'ont pas été masqués. */
  loadActiveMessages(showPopups = false): void {
    this.api.getActiveMessages().subscribe({
      next: (messages) => {
        this.activeMessages = messages;
        if (showPopups) {
          const shown = this.shownMessageIds();
          this.popupQueue = messages.filter((m) => !m.popupDismissed && !shown.includes(m.id));
          this.messagesChecked = true;
          this.nextPopup();
        }
      },
      error: (e) => {
        console.error(e);
        if (showPopups) {
          this.messagesChecked = true;
          this.myTasks.messagesDone = true;
          this.myTasks.maybeShowMyTasks();
        }
      }
    });
  }

  /** Message épinglé sous le bandeau (si l'utilisateur ne l'a pas fermé). */
  get pinnedMessage(): ActiveMessage | undefined {
    return this.activeMessages.find((m) => m.pinned && !m.pinDismissed);
  }

  /** Ferme la fenêtre du message (POST …/dismiss si « Ne plus afficher » est coché) et présente le suivant. */
  closePopup(): void {
    const m = this.popupMessage;
    if (!m) {
      return;
    }
    if (this.popupDontShowAgain) {
      m.popupDismissed = true;
      this.api.dismissMessage(m.id, 'popup').subscribe({ error: (e) => console.error(e) });
    }
    // Sans « Ne plus afficher » : présenté de nouveau à la prochaine ouverture de l'application
    sessionPrefs.set(MessagesService.SHOWN_MESSAGES_KEY, JSON.stringify([...this.shownMessageIds(), m.id]));
    this.nextPopup();
  }

  /** Ferme le message épinglé pour soi (POST /api/messages/{id}/dismiss?kind=pinned). */
  closePinned(): void {
    const m = this.pinnedMessage;
    if (m) {
      m.pinDismissed = true;
      this.api.dismissMessage(m.id, 'pinned').subscribe({ error: (e) => console.error(e) });
    }
  }

  /** Message suivant ; quand il n'y en a plus, « Mes tâches » peut s'afficher. */
  private nextPopup(): void {
    this.popupDontShowAgain = false;
    this.popupMessage = this.popupQueue.shift();
    if (!this.popupMessage) {
      this.myTasks.messagesDone = this.messagesChecked;
      this.myTasks.maybeShowMyTasks();
    }
  }

  /** Messages déjà présentés pendant cette session du navigateur. */
  private shownMessageIds(): number[] {
    try {
      return JSON.parse(sessionPrefs.get(MessagesService.SHOWN_MESSAGES_KEY) ?? '[]');
    } catch {
      return [];
    }
  }

  // ===== Écrans des messages : historique personnel, gestion et e-mail (bureau) =====

  /** E-mail du bureau à tous les membres (pas en vue « comme un autre », ni en lecture seule) */
  get canSendBureauEmail(): boolean {
    return this.state.isBureau && !this.state.readOnlyView && !this.state.readOnlyBlocked;
  }

  /** Change de vue (selon les droits) et charge ses données. */
  showMessagesView(view: 'inbox' | 'manage' | 'email'): void {
    if (view === 'email' && this.canSendBureauEmail) {
      return;
    }
    if (view === 'manage' && this.state.isBureau) {
      this.loadMessages();
    } else {
      this.loadInbox();
    }
  }

  /** GET /api/messages/inbox. */
  loadInbox(): void {
    this.inboxLoading = true;
    this.api.getMessageInbox().subscribe({
      next: (messages) => {
        this.inboxMessages = messages;
        this.inboxLoading = false;
      },
      error: (e: HttpErrorResponse) => {
        this.inboxLoading = false;
        this.state.onReadError(e);
      }
    });
  }

  /** Efface un message de l'historique de l'utilisateur (il ne s'affiche plus du tout pour lui). */
  deleteInboxMessage(m: ActiveMessage): void {
    this.api.deleteInboxMessage(m.id).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.inboxMessages = this.inboxMessages.filter((x) => x.id !== m.id);
        this.activeMessages = this.activeMessages.filter((x) => x.id !== m.id);
        this.state.showToast('Message effacé');
      }
    });
  }

  /** Efface tout l'historique personnel après confirmation (DELETE /api/messages/inbox). */
  clearInbox(): void {
    if (this.inboxMessages.length === 0 || !window.confirm(`Effacer ${plural(this.inboxMessages.length, 'message')} de votre historique ?`)) {
      return;
    }
    this.api.clearMessageInbox().subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        const ids = new Set(this.inboxMessages.map((m) => m.id));
        this.inboxMessages = [];
        this.activeMessages = this.activeMessages.filter((m) => !ids.has(m.id));
        this.state.showToast('Historique des messages effacé');
      }
    });
  }

  /** GET /api/messages (bureau). */
  loadMessages(): void {
    this.api.getMessages().subscribe({
      next: (messages) => (this.managed = messages),
      error: (e: HttpErrorResponse) => this.state.onReadError(e)
    });
  }

  /** Nouveau message (affiché à partir d'aujourd'hui). */
  newMessage(): void {
    this.messageDraft = { title: '', body: '', startDate: todayIso(), endDate: null, pinned: false };
  }

  /** Passe un message en modification (copie modifiable). */
  editMessage(m: UserMessage): void {
    this.messageDraft = { ...m };
  }

  /** POST /api/messages (nouveau) ou PUT /api/messages/{id}. */
  saveMessage(): void {
    const draft = this.messageDraft;
    if (this.messageSaving) {
      return;
    }
    if (!draft || !draft.title?.trim()) {
      this.state.showToast('Le titre du message est obligatoire');
      return;
    }
    const payload: UserMessage = {
      title: draft.title.trim(),
      body: draft.body ?? '',
      startDate: draft.startDate || null,
      endDate: draft.endDate || null,
      pinned: !!draft.pinned
    };
    const request = draft.id ? this.api.updateMessage(draft.id, payload) : this.api.createMessage(payload);
    this.messageSaving = true;
    request.subscribe({
      error: (e: HttpErrorResponse) => {
        this.messageSaving = false;
        this.state.onWriteError(e);
      },
      next: () => {
        this.messageSaving = false;
        this.messageDraft = undefined;
        this.loadMessages();
        this.loadActiveMessages();
        this.state.showToast('Message enregistré');
      }
    });
  }

  /**
   * Épingle (ou désépingle) un message directement depuis la liste, sans ouvrir le formulaire : le message épinglé
   * s'affiche sous le bandeau (un seul à la fois, le serveur désépingle les autres). PUT /api/messages/{id}.
   */
  togglePinMessage(m: UserMessage): void {
    if (!m.id) {
      return;
    }
    const payload: UserMessage = { title: m.title, body: m.body ?? '', startDate: m.startDate || null,
      endDate: m.endDate || null, pinned: !m.pinned };
    this.api.updateMessage(m.id, payload).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.loadMessages();
        this.loadActiveMessages();
        this.state.showToast(payload.pinned ? 'Message épinglé sous le bandeau' : 'Message désépinglé');
      }
    });
  }

  /** DELETE /api/messages/{id} après confirmation. */
  deleteMessage(m: UserMessage): void {
    if (!m.id || !window.confirm(`Supprimer le message « ${m.title} » ?`)) {
      return;
    }
    this.api.deleteMessage(m.id).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        if (this.messageDraft?.id === m.id) {
          this.messageDraft = undefined;
        }
        this.loadMessages();
        this.loadActiveMessages();
        this.state.showToast('Message supprimé');
      }
    });
  }

  /** État d'un message (gestion) : affiché, à venir ou terminé. */
  messageStateLabel(m: UserMessage): string {
    switch (m.state) {
      case 'ACTIVE': return 'Affiché';
      case 'UPCOMING': return 'À venir';
      default: return 'Terminé';
    }
  }

  /** « du 01/12/2026 au 15/12/2026 », « à partir du … », « jusqu'au … », « sans limite de date » */
  messagePeriod(m: { startDate?: string | null; endDate?: string | null }): string {
    return periodLabel(m.startDate, m.endDate);
  }
}
