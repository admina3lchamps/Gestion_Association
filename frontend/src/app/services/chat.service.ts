import { Injectable } from '@angular/core';
import { MODULES } from '../../modules';
import { HttpErrorResponse } from '@angular/common/http';
import { Subject, Subscription, takeUntil } from 'rxjs';
import { ChatAttachment, ChatAttachmentRequest, ChatConversation, ChatLinkTarget, ChatMessage, ChatMessagePage, ChatPerson, FavoriteKind } from '../models/planning.models';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { NavService } from './nav.service';
import { ItemLinksService, KindDef } from './item-links.service';
import { onAndroidEvent } from '../utils/android';
import { normalizeForSearch } from '../utils/text';

interface LinkPicker {
  kinds: KindDef[];
  target: FavoriteKind;
  search: string;
  items: ChatLinkTarget[];
  results: ChatLinkTarget[];
  loading: boolean;
  failed: boolean;
}

/**
 * Messagerie instantanée (Échanges › Messagerie) : conversations, fil affiché, envoi, non lus.
 *
 * Pas de connexion permanente au serveur : une relève régulière (toutes les 3 s pour le fil affiché, 6 s pour la liste
 * des conversations, 30 s pour la pastille des menus quand la messagerie n'est pas à l'écran), suspendue quand
 * l'application est en arrière-plan. Le contenu n'est jamais conservé sur l'appareil (ni localStorage ni cache).
 * Indisponible quand les administrateurs l'ont désactivée et en « Vue comme une personne » (refusée aussi par le serveur).
 * Conversations entre membres désactivées (`solo`) : seul le fil commun existe, ouvert directement.
 */
@Injectable({ providedIn: 'root' })
export class ChatService {
  private static readonly POLL_MS = 3000;

  conversations: ChatConversation[] = [];
  loaded = false;
  /** Conversation affichée */
  activeId?: number;
  messages: ChatMessage[] = [];
  hasMore = false;
  loadingThread = false;
  loadingOlder = false;
  /** Dernier message lu par tous les autres participants (coche « lu ») */
  seenUpTo: number | null = null;
  draft = '';
  /** Photo jointe au message en cours (adresse « data:image/jpeg… ») */
  pendingImage?: string;
  /** Le libellé n'est qu'un aperçu : le serveur le relit au moment d'envoyer. */
  pendingLink?: { target: FavoriteKind; id: number; label: string };
  linkPicker?: LinkPicker;
  private linkRequest?: Subscription;
  sending = false;
  users: ChatPerson[] = [];
  /** Sondage, message du bureau ou photos de la galerie à partager : fenêtre de choix de la conversation (dialogs/chat-share-dialog) */
  share?: { kind: 'POLL' | 'MESSAGE' | 'PHOTOS'; id?: number; ids?: number[]; title: string; done?: () => void };
  static readonly MAX_SHARED_PHOTOS = 10;
  /** Le fil doit défiler : « bottom » (ouverture, envoi) ou « new » (message reçu : seulement si le bas était affiché) */
  readonly scrolled = new Subject<'bottom' | 'new'>();

  private unreadCount = 0;
  private tick = 0;
  private pollingThread = false;
  private pollingList = false;
  private readonly profileChanged = new Subject<void>();
  /** Un envoi local ne doit pas faire sauter les messages reçus entre deux relèves. */
  private fetchedThrough = 0;
  /** Conversation à ouvrir dès que la liste est chargée (lien d'une notification) */
  private pendingOpen?: number;
  private activeCache?: ChatConversation;

  constructor(private api: PlanningApiService, private state: AppStateService, private nav: NavService,
              readonly links: ItemLinksService) {
    nav.changed.subscribe(() => this.closeLinks());
  }

  /** Messagerie utilisable par la personne connectée. */
  get enabled(): boolean {
    return !!MODULES['comms:chat'] && this.state.settingsLoaded && this.state.chatEnabled && !!this.state.me && !this.state.me.viewAsUser;
  }

  /** Seul le fil commun « Association » est disponible (conversations entre membres désactivées par les administrateurs). */
  get solo(): boolean {
    return !this.state.chatPrivateEnabled;
  }

  get onPage(): boolean {
    return this.nav.page === 'comms' && this.nav.sub === 'chat';
  }

  get active(): ChatConversation | undefined {
    if (this.activeCache?.id !== this.activeId) {
      this.activeCache = this.conversations.find((c) => c.id === this.activeId);
    }
    return this.activeCache;
  }

  /** Messages non lus, toutes conversations confondues (pastille de la rubrique Échanges). */
  get unreadTotal(): number {
    return this.enabled ? this.unreadCount : 0;
  }

  /** Démarre la relève (une fois, au lancement de l'application). */
  start(): void {
    if (!MODULES['comms:chat']) return;
    setInterval(() => this.poll(), ChatService.POLL_MS);
    const resume = () => {
      if (!document.hidden) {
        this.tick = 0;
        this.poll();
      }
    };
    document.addEventListener('visibilitychange', resume);
    onAndroidEvent('resume', resume);
  }

  /** Affichage de la page Messagerie. */
  enter(): void {
    if (this.enabled) {
      this.loadConversations();
      this.loadUsers();
    }
  }

  private poll(): void {
    if (!this.enabled || document.hidden) {
      return;
    }
    this.tick++;
    if (this.onPage) {
      if (this.activeId !== undefined && !this.loadingThread) {
        this.pollThread();
      }
      if (this.tick % 2 === 0 || !this.loaded) {
        this.loadConversations();
      }
    } else if (this.tick % 10 === 1) {
      this.api.getChatUnread().pipe(takeUntil(this.profileChanged)).subscribe({
        next: (u) => (this.unreadCount = u.total), error: (e: HttpErrorResponse) => this.onReadError(e)
      });
    }
  }

  loadConversations(): void {
    if (this.pollingList) {
      return;
    }
    this.pollingList = true;
    this.api.getChatConversations().pipe(takeUntil(this.profileChanged)).subscribe({
      next: (list) => {
        this.pollingList = false;
        this.loaded = true;
        this.setConversations(list);
        if (this.pendingOpen !== undefined && list.some((c) => c.id === this.pendingOpen)) {
          const id = this.pendingOpen;
          this.pendingOpen = undefined;
          this.open(id);
        } else if (this.activeId !== undefined && !list.some((c) => c.id === this.activeId)) {
          this.closeThread();
          this.state.showToast('Cette conversation n\'est plus disponible');
        }
        // Fil commun seul : il s'ouvre directement, sans passer par la liste
        if (this.solo && this.onPage && this.activeId === undefined && list.length > 0) {
          this.open(list[0].id);
        }
      },
      error: (e: HttpErrorResponse) => {
        this.pollingList = false;
        this.onReadError(e);
      }
    });
  }

  loadUsers(): void {
    if (this.solo) {
      return;
    }
    this.api.getChatUsers().pipe(takeUntil(this.profileChanged)).subscribe({
      next: (users) => (this.users = users),
      error: (e: HttpErrorResponse) => {
        this.onReadError(e);
        this.state.showToast('Impossible de charger la liste des participants');
      }
    });
  }

  /** Ouvre une conversation : derniers messages, puis marquée comme lue. */
  open(id: number): void {
    if (!this.conversations.some((c) => c.id === id)) {
      this.pendingOpen = id;
      this.loadConversations();
      return;
    }
    if (this.activeId === id && this.messages.length > 0) {
      this.scrolled.next('bottom');
      return;
    }
    this.activeId = id;
    this.closeLinks();
    this.fetchedThrough = 0;
    this.messages = [];
    this.hasMore = false;
    this.seenUpTo = null;
    this.draft = '';
    this.pendingImage = undefined;
    this.pendingLink = undefined;
    this.loadingThread = true;
    this.api.getChatMessages(id).pipe(takeUntil(this.profileChanged)).subscribe({
      next: (page) => {
        if (this.activeId !== id) {
          return;
        }
        this.loadingThread = false;
        this.merge(page.messages);
        this.fetchedThrough = page.messages.at(-1)?.id ?? 0;
        this.hasMore = page.hasMore;
        this.seenUpTo = page.seenUpTo ?? null;
        this.scrolled.next('bottom');
        this.markRead();
      },
      error: (e: HttpErrorResponse) => {
        if (this.activeId !== id) {
          return;
        }
        this.loadingThread = false;
        this.closeThread();
        this.onReadError(e);
      }
    });
  }

  /** Smartphone : retour à la liste des conversations. */
  closeThread(): void {
    this.closeLinks();
    this.activeId = undefined;
    this.loadingThread = false;
    this.messages = [];
    this.draft = '';
    this.pendingImage = undefined;
    this.pendingLink = undefined;
  }

  /** Messages précédents ; `done` est appelé une fois la liste complétée (conservation de la position de lecture). */
  loadOlder(done: () => void): void {
    const id = this.activeId;
    const first = this.messages[0]?.id;
    if (id === undefined || first === undefined || this.loadingOlder) {
      return;
    }
    this.loadingOlder = true;
    this.api.getChatMessages(id, { before: first }).pipe(takeUntil(this.profileChanged)).subscribe({
      next: (page) => {
        this.loadingOlder = false;
        if (this.activeId === id) {
          this.messages = [...page.messages, ...this.messages];
          this.hasMore = page.hasMore;
          done();
        }
      },
      error: (e: HttpErrorResponse) => {
        this.loadingOlder = false;
        this.onReadError(e);
      }
    });
  }

  private pollThread(): void {
    const id = this.activeId;
    if (id === undefined || this.pollingThread) {
      return;
    }
    this.pollingThread = true;
    this.api.getChatMessages(id, { after: this.fetchedThrough, from: this.messages[0]?.id }).pipe(takeUntil(this.profileChanged)).subscribe({
      next: (page) => {
        this.pollingThread = false;
        if (this.activeId === id) {
          this.applyNews(page);
        }
      },
      error: (e: HttpErrorResponse) => {
        this.pollingThread = false;
        this.onReadError(e);
      }
    });
  }

  private applyNews(page: ChatMessagePage): void {
    this.fetchedThrough = page.messages.at(-1)?.id ?? this.fetchedThrough;
    const fresh = this.merge(page.messages);
    if (page.deletedIds.length > 0 && this.messages.some((m) => page.deletedIds.includes(m.id))) {
      this.clearDeleted(new Set(page.deletedIds));
    }
    this.seenUpTo = page.seenUpTo ?? null;
    if (fresh.length > 0) {
      this.scrolled.next('new');
      if (fresh.some((m) => !m.mine)) {
        this.markRead();
      }
    }
  }

  /** Ajoute les messages encore inconnus (dans l'ordre) ; renvoie ceux qui ont été ajoutés. */
  private merge(incoming: ChatMessage[]): ChatMessage[] {
    const known = new Set(this.messages.map((m) => m.id));
    const fresh = incoming.filter((m) => !known.has(m.id));
    if (fresh.length > 0) {
      this.messages = [...this.messages, ...fresh].sort((a, b) => a.id - b.id);
    }
    return fresh;
  }

  private markRead(): void {
    const id = this.activeId;
    const last = this.fetchedThrough;
    const conversation = this.active;
    if (id === undefined || !last || document.hidden || !this.onPage) {
      return;
    }
    if (conversation && conversation.unread > 0) {
      conversation.unread = 0;
      this.countUnread();
    }
    this.api.markChatRead(id, last).pipe(takeUntil(this.profileChanged)).subscribe({ error: (e: HttpErrorResponse) => this.onReadError(e) });
  }

  /** Seuls les libellés et précisions du type choisi sont chargés, pas les fiches. */
  chooseLink(target: FavoriteKind = 'task'): void {
    this.closeLinks();
    const kinds = this.links.visible();
    if (!kinds.some((k) => k.kind === target) || !this.active) {
      this.state.showToast('Ce lien n’est pas disponible');
      return;
    }
    const picker: LinkPicker = { kinds, target, search: '', items: [], results: [], loading: true, failed: false };
    this.linkPicker = picker;
    const seasonId = this.state.selectedSeasonId ?? this.state.season?.id;
    this.linkRequest = this.api.getChatLinks(target, seasonId == null ? {} : { seasonId }).subscribe({
      next: (items) => {
        picker.items = items;
        picker.loading = false;
        this.filterLinks(picker.search);
      },
      error: (e: HttpErrorResponse) => {
        picker.loading = false;
        picker.failed = true;
        this.state.onReadError(e);
      }
    });
  }

  filterLinks(search: string): void {
    const picker = this.linkPicker;
    if (!picker) return;
    picker.search = search;
    const q = normalizeForSearch(search.trim());
    picker.results = q ? picker.items.filter((item) => normalizeForSearch(`${item.label} ${item.sub ?? ''}`).includes(q)) : picker.items;
  }

  closeLinks(): void {
    this.linkRequest?.unsubscribe();
    if (this.linkRequest) this.links.cancel();
    this.linkRequest = undefined;
    this.linkPicker = undefined;
  }

  attachLink(item: ChatLinkTarget): void {
    if (!this.linkPicker) return;
    this.pendingLink = { target: this.linkPicker.target, id: item.id, label: item.label };
    this.closeLinks();
  }

  /** Relire l'existence et la saison avant de quitter la conversation. */
  openLink(a: ChatAttachment): void {
    const { id, target } = a;
    if (!id || !target || !this.links.visible().some((k) => k.kind === target)) {
      this.state.showToast('Ce lien n’est pas disponible sur cet appareil ou pour votre profil');
      return;
    }
    this.closeLinks();
    this.linkRequest = this.api.getChatLinks(target, { id }).subscribe({
      next: ([item]) => {
        if (item) this.links.open(target, id, item.seasonId);
        else this.state.showToast('Cet élément a été supprimé ou n’est plus disponible');
      },
      error: (e: HttpErrorResponse) => this.state.onReadError(e)
    });
  }

  /** Photo choisie : réduite avant l'envoi (voir utils/photo.ts). */
  send(): void {
    const id = this.activeId;
    const body = this.draft.trim();
    const image = this.pendingImage;
    const link = this.pendingLink;
    if (id === undefined || this.sending || (!body && !image && !link)) {
      return;
    }
    this.sending = true;
    const attachment: ChatAttachmentRequest | undefined = link ? { kind: 'LINK', target: link.target, id: link.id } : undefined;
    this.api.sendChatMessage(id, body, image, attachment).pipe(takeUntil(this.profileChanged)).subscribe({
      next: (message) => {
        this.sending = false;
        if (this.activeId === id) {
          if (this.draft.trim() === body) this.draft = '';
          if (this.pendingImage === image) this.pendingImage = undefined;
          if (this.pendingLink === link) this.pendingLink = undefined;
        }
        this.sent(id, message);
      },
      error: (e: HttpErrorResponse) => {
        this.sending = false;
        this.onWriteError(e);
      }
    });
  }

  /** Envoie une pièce jointe seule (sondage ou message du bureau partagé, lien vers un document). */
  sendAttachment(id: number, attachment: ChatAttachmentRequest, done?: () => void): void {
    this.api.sendChatMessage(id, '', undefined, attachment).pipe(takeUntil(this.profileChanged)).subscribe({
      next: (message) => {
        this.sent(id, message);
        done?.();
      },
      error: (e: HttpErrorResponse) => this.onWriteError(e)
    });
  }

  private sent(id: number, message: ChatMessage): void {
    if (this.activeId === id) {
      this.merge([message]);
      this.scrolled.next('bottom');
    }
    const conversation = this.conversations.find((c) => c.id === id);
    if (conversation) {
      conversation.last = message;
      conversation.activityAt = message.createdAt;
      this.setConversations(this.conversations);
    }
  }

  /** Partage d'un sondage ou d'un message du bureau : choix de la conversation. */
  openShare(kind: 'POLL' | 'MESSAGE', id: number, title: string): void {
    this.share = { kind, id, title };
    this.loadConversations();
  }

  /** Partage de photos de la galerie (1 à 10) : un seul message, qui ne recopie pas les images ; `done` après l'envoi. */
  openSharePhotos(ids: number[], done?: () => void): void {
    if (ids.length >= 1 && ids.length <= ChatService.MAX_SHARED_PHOTOS) {
      this.share = { kind: 'PHOTOS', ids, title: ids.length === 1 ? '1 photo' : `${ids.length} photos`, done };
      this.loadConversations();
    }
  }

  shareTo(conversation: ChatConversation): void {
    const share = this.share;
    if (share) {
      this.sendAttachment(conversation.id, { kind: share.kind, id: share.id, ids: share.ids }, () => {
        this.share = undefined;
        this.state.showToast(`Partagé dans « ${conversation.title} »`);
        share.done?.();
      });
    }
  }

  /** Refus du serveur : les réglages de la messagerie ont peut-être changé (désactivée, fil commun seul). */
  private onWriteError(e: HttpErrorResponse): void {
    if (e.status === 403) {
      this.state.loadSettings();
    }
    this.state.onWriteError(e);
  }

  deleteMessage(message: ChatMessage): void {
    this.api.deleteChatMessage(message.id).pipe(takeUntil(this.profileChanged)).subscribe({
      next: () => {
        this.clearDeleted(new Set([message.id]));
        this.loadConversations();
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** Un message supprimé disparaît du fil, sans mention. */
  private clearDeleted(ids: Set<number>): void {
    this.messages = this.messages.filter((m) => !ids.has(m.id));
  }

  /** Conversation à deux avec cette personne (existante ou nouvelle), ou nouveau groupe ; `done` après ouverture. */
  create(kind: 'DIRECT' | 'GROUP', members: string[], title: string | undefined, done: () => void): void {
    this.api.openChatConversation(kind, members, title).pipe(takeUntil(this.profileChanged)).subscribe({
      next: (conversation) => {
        this.upsert(conversation);
        this.open(conversation.id);
        done();
      },
      error: (e: HttpErrorResponse) => this.onWriteError(e)
    });
  }

  updateGroup(id: number, title: string, members: string[], done: () => void): void {
    this.api.updateChatGroup(id, title, members).pipe(takeUntil(this.profileChanged)).subscribe({
      next: (conversation) => {
        this.upsert(conversation);
        this.state.showToast('Groupe enregistré');
        done();
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  leaveGroup(id: number, done: () => void): void {
    this.api.leaveChatGroup(id).pipe(takeUntil(this.profileChanged)).subscribe({ next: () => this.removed(id, done), error: (e: HttpErrorResponse) => this.state.onWriteError(e) });
  }

  /** Conversation à deux : retirée de sa messagerie ; groupe géré par la personne : supprimé pour tous. */
  deleteConversation(id: number, done: () => void): void {
    this.api.deleteChatConversation(id).pipe(takeUntil(this.profileChanged)).subscribe({ next: () => this.removed(id, done), error: (e: HttpErrorResponse) => this.state.onWriteError(e) });
  }

  private removed(id: number, done: () => void): void {
    if (this.activeId === id) {
      this.closeThread();
    }
    this.setConversations(this.conversations.filter((c) => c.id !== id));
    done();
  }

  private upsert(conversation: ChatConversation): void {
    this.setConversations([conversation, ...this.conversations.filter((c) => c.id !== conversation.id)]);
  }

  /** « Association » d'abord, puis de la plus récente à la plus ancienne (même ordre que le serveur). */
  private setConversations(list: ChatConversation[]): void {
    this.conversations = [...list].sort((a, b) =>
      Number(b.kind === 'GENERAL') - Number(a.kind === 'GENERAL') || b.activityAt.localeCompare(a.activityAt) || b.id - a.id);
    this.activeCache = undefined;
    // La conversation affichée est lue au fur et à mesure
    const active = this.active;
    if (active && !document.hidden && this.onPage) {
      active.unread = 0;
    }
    this.countUnread();
  }

  private countUnread(): void {
    this.unreadCount = this.conversations.reduce((n, c) => n + c.unread, 0);
  }

  /** Messagerie désactivée entre-temps (ou changement de vue) : les paramètres sont relus, la rubrique disparaît. */
  private onReadError(e: HttpErrorResponse): void {
    if (e.status === 403 && this.state.chatEnabled) {
      this.state.loadSettings();
    } else if (e.status === 404 && this.activeId !== undefined) {
      this.loadConversations();
    }
  }

  /** Changement de compte ou de vue : rien ne reste de la messagerie du compte précédent. */
  reset(): void {
    this.profileChanged.next();
    this.pollingList = this.pollingThread = this.loadingOlder = this.sending = false;
    this.conversations = [];
    this.loaded = false;
    this.unreadCount = 0;
    this.users = [];
    this.share = undefined;
    this.pendingOpen = undefined;
    this.closeThread();
    this.tick = 0;
    if (this.onPage) {
      this.enter();
    }
  }
}
