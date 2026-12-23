import { PluralPipe } from '../components/plural.pipe';
import { AfterViewChecked, Component, ElementRef, OnDestroy, OnInit, ViewChild, inject, ChangeDetectionStrategy } from '@angular/core';
import { AvatarsService } from '../services/avatars.service';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { Subscription } from 'rxjs';
import { ChatAttachment, ChatConversation, ChatMessage, ChatPerson, SharePointItem } from '../models/planning.models';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { ChatService } from '../services/chat.service';
import { NavService } from '../services/nav.service';
import { PollsService } from '../services/polls.service';
import { injectPhotos } from '../../modules';
import { PlanningApiService } from '../services/planning-api.service';
import { IconComponent } from '../components/icon.component';
import { SharePointBrowserComponent } from '../components/sharepoint-browser.component';
import { hueOf } from '../components/person.component';
import { initialsOf, normalizeForSearch } from '../utils/text';
import { resizePhoto } from '../utils/photo';
import { DOCUMENT_FILE_TYPES } from '../utils/files';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { screenRefresh } from '../utils/screen-refresh';

/**
 * Échanges › Messagerie : liste des conversations et fil de messages (deux colonnes sur ordinateur ; sur smartphone, la
 * liste puis le fil en plein écran, avec retour). État, relève et appels au serveur : ChatService.
 * Conversations entre membres désactivées (chat.solo) : le fil commun est affiché directement, sans liste.
 * Trombone : photo, lien interne, document (lien vers un fichier SharePoint) ou sondage.
 */
@Component({
  selector: 'section[app-chat-page]',
  host: { class: 'panel bare' },
  standalone: true,
  imports: [PluralPipe, CommonModule, FormsModule, IconComponent, SharePointBrowserComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './chat-page.component.html'
})
export class ChatPageComponent implements OnInit, AfterViewChecked, OnDestroy {
  protected readonly chat = inject(ChatService);
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  private readonly api = inject(PlanningApiService);
  private readonly polls = inject(PollsService);
  protected readonly photos = injectPhotos();
  /** Images de profil : la pastille d'une personne porte l'image qu'elle a choisie */
  protected readonly avatars = inject(AvatarsService);

  /** Photos partagées dont l'image n'existe plus (supprimées de la galerie depuis) */
  readonly goneShared = new Set<number>();
  private readonly sharedCache = new Map<string, number[]>();

  /** Identifiants des photos d'une pièce jointe PHOTOS (même tableau à chaque appel : la liste n'est pas recréée). */
  sharedPhotos(a: ChatAttachment): number[] {
    const key = a.text ?? '';
    let ids = this.sharedCache.get(key);
    if (!ids) {
      ids = /^\d+(,\d+)*$/.test(key) ? key.split(',').map(Number) : [];
      this.sharedCache.set(key, ids);
    }
    return ids;
  }

  trackShared(_: number, id: number): number {
    return id;
  }
  private readonly nav = inject(NavService);

  /** Dossier SharePoint qui reçoit les documents envoyés depuis l'appareil */
  private static readonly FOLDER = 'Messagerie';
  protected readonly documentFileTypes = DOCUMENT_FILE_TYPES;

  @ViewChild('scroller') private scroller?: ElementRef<HTMLElement>;
  @ViewChild('box') private box?: ElementRef<HTMLElement>;
  @ViewChild('composer') private composer?: ElementRef<HTMLTextAreaElement>;

  /** Recherche dans la liste des conversations */
  search = '';
  /** Des messages sont arrivés alors que le bas du fil n'était pas affiché */
  newBelow = false;
  /** Photo affichée en grand */
  zoomId?: number;

  get zoom(): ChatMessage | undefined {
    return this.zoomId === undefined ? undefined : this.chat.messages.find((m) => m.id === this.zoomId && m.image);
  }
  /** Menu du trombone */
  attachMenu = false;
  /** Fenêtre « Joindre un document » : nom et adresse du document retenu */
  showDocument = false;
  docName = '';
  docUrl = '';
  /** Document choisi dans SharePoint ou déposé depuis l'appareil (sinon : lien saisi à la main) */
  docChosen = false;
  docUploading = false;
  docPicker = false;

  /** Fenêtre « Nouvelle conversation » */
  showNew = false;
  newGroup = false;
  /** Fenêtre « Groupe » (participants, nom) : conversation concernée */
  info?: ChatConversation;
  groupTitle = '';
  peopleSearch = '';
  picked = new Set<string>();
  shownUsers: ChatPerson[] = [];

  /** Smartphone : hauteur et position de la zone visible (le clavier la réduit) */
  viewportHeight = window.innerHeight;
  viewportTop = 0;

  private pinned = true;
  private subscription?: Subscription;
  private listCache: ChatConversation[] = [];
  private listKey?: ChatConversation[];
  private listSearch = '';
  private readonly fitViewport = () => {
    const vv = window.visualViewport;
    this.viewportHeight = Math.round(vv?.height ?? window.innerHeight);
    this.viewportTop = Math.round(vv?.offsetTop ?? 0);
  };

  constructor() {
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : conversations et participants relus
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => this.chat.enter());
  }

  ngOnInit(): void {
    this.subscription = this.chat.scrolled.subscribe((kind) => {
      if (kind === 'bottom' || this.pinned) {
        this.pinned = true;
        this.newBelow = false;
        setTimeout(() => this.toBottom());
      } else {
        this.newBelow = true;
      }
    });
    window.visualViewport?.addEventListener('resize', this.fitViewport);
    window.visualViewport?.addEventListener('scroll', this.fitViewport);
    this.chat.enter();
  }

  ngOnDestroy(): void {
    this.subscription?.unsubscribe();
    window.visualViewport?.removeEventListener('resize', this.fitViewport);
    window.visualViewport?.removeEventListener('scroll', this.fitViewport);
  }

  /**
   * La messagerie occupe la hauteur restante de la fenêtre (le fil défile dans sa propre zone) : sur ordinateur, et sur
   * smartphone quand seul le fil commun existe (affiché dans la page, au-dessus de la barre du bas).
   */
  ngAfterViewChecked(): void {
    const box = this.box?.nativeElement;
    const mobile = this.appearance.isMobile;
    if (box && (!mobile || this.chat.solo)) {
      const available = (mobile ? this.viewportHeight : window.innerHeight) - (box.getBoundingClientRect().top + window.scrollY);
      const height = `${Math.max(mobile ? 300 : 420, Math.round(available - (mobile ? 84 : 24)))}px`;
      if (box.style.height !== height) {
        box.style.height = height;
      }
    } else if (box && box.style.height) {
      box.style.height = '';
    }
  }

  /** Conversations filtrées par la recherche (liste mise en cache : utilisée par un *ngFor). */
  get list(): ChatConversation[] {
    if (this.listKey !== this.chat.conversations || this.listSearch !== this.search) {
      this.listKey = this.chat.conversations;
      this.listSearch = this.search;
      const needle = normalizeForSearch(this.search.trim());
      this.listCache = needle ? this.chat.conversations.filter((c) => normalizeForSearch(c.title).includes(needle)) : this.chat.conversations;
    }
    return this.listCache;
  }

  trackById(_: number, item: { id: number }): number {
    return item.id;
  }

  trackByUsername(_: number, item: ChatPerson): string {
    return item.username;
  }

  // ===== Affichage =====

  initials(name: string): string {
    return initialsOf(name);
  }

  hue(name: string): number {
    return hueOf(name);
  }

  /** Conversation à deux : clé de l'image de l'autre personne (son compte), pour sa pastille. */
  directKey(c: ChatConversation): string | null {
    const me = (this.state.me?.viewAsUser?.username ?? this.state.me?.username ?? '').toLowerCase();
    return c.members.find((m) => m.username.toLowerCase() !== me)?.key ?? null;
  }

  subtitle(c: ChatConversation): string {
    if (c.kind === 'GENERAL') {
      return 'Tous les membres de l\'association';
    }
    if (c.kind === 'DIRECT') {
      return 'Conversation privée';
    }
    return `${c.members.length} participants : ${c.members.map((m) => m.name).join(', ')}`;
  }

  preview(c: ChatConversation): string {
    const last = c.last;
    if (!last) {
      return c.kind === 'GENERAL' ? 'Le fil commun à tous les membres' : 'Aucun message';
    }
    const who = last.mine ? 'Vous : ' : c.kind === 'DIRECT' ? '' : `${last.senderName.split(' ')[0]} : `;
    return who + (last.body || (last.image ? 'Photo' : this.attachmentLabel(last.attachment)));
  }

  private attachmentLabel(a?: ChatAttachment | null): string {
    return !a ? '' : a.kind === 'POLL' ? `Sondage : ${a.title}` : a.kind === 'MESSAGE' ? `Message du bureau : ${a.title}`
      : a.kind === 'LINK' ? `${this.chat.links.name(a.target)} : ${a.title}`
      : a.kind === 'PHOTOS' ? a.title : `Document : ${a.title}`;
  }

  /** Heure du jour même, sinon « hier », le jour de la semaine ou la date. */
  shortDate(iso: string): string {
    const date = new Date(iso);
    const days = this.daysAgo(date);
    if (days === 0) {
      return this.time(iso);
    }
    if (days === 1) {
      return 'hier';
    }
    return days < 7 ? date.toLocaleDateString('fr-FR', { weekday: 'short' })
      : date.toLocaleDateString('fr-FR', { day: '2-digit', month: '2-digit', year: '2-digit' });
  }

  time(iso: string): string {
    return new Date(iso).toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
  }

  /** Premier message d'une journée : séparateur « Aujourd'hui », « Hier » ou la date. */
  showDay(index: number): boolean {
    return index === 0 || this.chat.messages[index].createdAt.slice(0, 10) !== this.chat.messages[index - 1].createdAt.slice(0, 10);
  }

  dayLabel(iso: string): string {
    const date = new Date(iso);
    const days = this.daysAgo(date);
    if (days === 0) {
      return 'Aujourd\'hui';
    }
    if (days === 1) {
      return 'Hier';
    }
    return date.toLocaleDateString('fr-FR', {
      weekday: 'long', day: 'numeric', month: 'long', year: date.getFullYear() === new Date().getFullYear() ? undefined : 'numeric'
    });
  }

  private daysAgo(date: Date): number {
    const start = (d: Date) => new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
    return Math.round((start(new Date()) - start(date)) / 86_400_000);
  }

  /** Nom de l'auteur au-dessus du premier message d'une série (fil commun et groupes). */
  showSender(index: number, c: ChatConversation): boolean {
    const m = this.chat.messages[index];
    return !m.mine && c.kind !== 'DIRECT' && (this.showDay(index) || this.chat.messages[index - 1].sender !== m.sender);
  }

  seen(m: ChatMessage): boolean {
    return m.mine && this.chat.seenUpTo !== null && m.id <= this.chat.seenUpTo;
  }

  canDelete(m: ChatMessage, c: ChatConversation): boolean {
    return m.mine || (c.kind === 'GENERAL' && !!this.state.me?.adminAccount && this.state.me?.profile === 'ADMIN');
  }

  imageUrl(m: ChatMessage): string {
    return this.api.chatImageUrl(m.id);
  }

  // ===== Fil =====

  onScroll(): void {
    const el = this.scroller?.nativeElement;
    if (el) {
      this.pinned = el.scrollHeight - el.scrollTop - el.clientHeight < 120;
      if (this.pinned) {
        this.newBelow = false;
      }
    }
  }

  toBottom(): void {
    const el = this.scroller?.nativeElement;
    if (el) {
      el.scrollTop = el.scrollHeight;
    }
    this.newBelow = false;
    this.pinned = true;
  }

  /** Photo chargée : le bas du fil reste affiché s'il l'était. */
  onImageLoad(): void {
    if (this.pinned) {
      this.toBottom();
    }
  }

  loadOlder(): void {
    const el = this.scroller?.nativeElement;
    const before = el?.scrollHeight ?? 0;
    this.chat.loadOlder(() => setTimeout(() => {
      if (el) {
        el.scrollTop += el.scrollHeight - before;
      }
    }));
  }

  // ===== Saisie =====

  /** Ordinateur : Entrée envoie, Maj + Entrée passe à la ligne ; smartphone : Entrée passe à la ligne. */
  onEnter(event: Event): void {
    const key = event as KeyboardEvent;
    if (!this.appearance.isMobile && !key.shiftKey && !key.isComposing) {
      event.preventDefault();
      this.send();
    }
  }

  send(): void {
    this.chat.send();
    const area = this.composer?.nativeElement;
    if (area) {
      area.style.height = '';
      area.focus();
    }
  }

  grow(area: HTMLTextAreaElement): void {
    area.style.height = 'auto';
    area.style.height = `${Math.min(area.scrollHeight + 2, 140)}px`;
  }

  pickPhoto(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = '';
    if (!file) {
      return;
    }
    const conversation = this.chat.activeId;
    resizePhoto(file).then(
      (data) => {
        if (conversation !== undefined && this.chat.activeId === conversation) this.chat.pendingImage = data;
      },
      () => this.state.showToast('Cette image ne peut pas être lue'));
  }

  // ===== Trombone : photo, document, sondage =====

  choosePhoto(input: HTMLInputElement): void {
    this.attachMenu = false;
    input.click();
  }

  /** Sondage créé depuis la conversation : publié dans l'onglet Sondages, puis envoyé ici. */
  newPoll(): void {
    this.attachMenu = false;
    const id = this.chat.activeId;
    if (id === undefined) {
      return;
    }
    if (!this.polls.canEdit) {
      this.state.showToast('Saison en consultation seule : un sondage ne peut pas y être créé');
      return;
    }
    this.polls.openNewModal((poll) => this.chat.sendAttachment(id, { kind: 'POLL', id: poll.id },
      () => this.state.showToast('Sondage publié et partagé dans la conversation')));
  }

  /** Sondage partagé : ouvert dans l'onglet Sondages, pour voter. */
  openPoll(a: ChatAttachment): void {
    if (a.id) {
      this.nav.go('comms', 'polls');
      this.polls.focusPoll(a.id);
    }
  }

  openDocument(): void {
    this.attachMenu = false;
    this.showDocument = true;
    this.clearDocument();
    this.docUploading = false;
    if (!this.state.sharePointConfig) {
      this.state.loadSharePointConfig();
    }
  }

  clearDocument(): void {
    this.docName = '';
    this.docUrl = '';
    this.docChosen = false;
    this.docPicker = false;
  }

  pickDocument(item: SharePointItem): void {
    if (!item.webUrl) {
      this.state.showToast('Adresse du fichier indisponible');
      return;
    }
    this.docName = item.name;
    this.docUrl = item.webUrl;
    this.docChosen = true;
    this.docPicker = false;
  }

  /** Fichier de l'appareil : déposé dans SharePoint (dossier « Messagerie », créé s'il n'existe pas), puis partagé par son lien. */
  uploadDocument(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = '';
    if (!file) {
      return;
    }
    this.docUploading = true;
    this.docPicker = false;
    this.api.uploadToRootFolder(ChatPageComponent.FOLDER, file).subscribe({
      next: (item) => {
        this.docUploading = false;
        this.pickDocument(item);
      },
      error: (e: HttpErrorResponse) => {
        this.docUploading = false;
        this.state.showToast(e.error?.message ?? 'Envoi du fichier vers SharePoint impossible');
      }
    });
  }

  sendDocument(): void {
    const id = this.chat.activeId;
    if (id !== undefined && this.docName.trim() && this.docUrl.trim()) {
      this.chat.sendAttachment(id, { kind: 'FILE', name: this.docName.trim(), url: this.docUrl.trim() }, () => (this.showDocument = false));
    }
  }

  // ===== Suppression =====

  /** Libellé du bouton de l'en-tête : supprimer la conversation, supprimer le groupe (gestionnaire) ou le quitter. */
  removeLabel(c: ChatConversation): string {
    return c.kind === 'DIRECT' ? 'Supprimer la conversation' : c.canManage ? 'Supprimer le groupe' : 'Quitter le groupe';
  }

  removeConversation(c: ChatConversation): void {
    if (c.kind === 'DIRECT') {
      if (window.confirm(`Supprimer la conversation avec ${c.title} de votre messagerie ?\n\nSes messages ne vous seront plus montrés ; `
          + `ils sont effacés définitivement quand ${c.title} la supprime aussi. La conversation revient si l'un de vous écrit de nouveau.`)) {
        this.chat.deleteConversation(c.id, () => this.state.showToast('Conversation supprimée'));
      }
    } else if (c.kind === 'GROUP') {
      this.info = c;
      if (c.canManage) {
        this.deleteGroup();
      } else {
        this.leaveGroup();
      }
      this.info = undefined;
    }
  }

  remove(m: ChatMessage): void {
    if (window.confirm(m.mine ? 'Supprimer ce message pour tout le monde ?' : `Supprimer ce message de ${m.senderName} pour tout le monde ?`)) {
      this.chat.deleteMessage(m);
    }
  }

  // ===== Nouvelle conversation et groupes =====

  openNew(): void {
    this.showNew = true;
    this.newGroup = false;
    this.groupTitle = '';
    this.peopleSearch = '';
    this.picked = new Set();
    this.chat.loadUsers();
    this.filterPeople();
  }

  filterPeople(): void {
    const needle = normalizeForSearch(this.peopleSearch.trim());
    this.shownUsers = needle ? this.chat.users.filter((u) => normalizeForSearch(u.name).includes(needle)) : this.chat.users;
  }

  /** Liste des personnes (chargée après l'ouverture de la fenêtre) : affichée dès sa réception. */
  get people(): ChatPerson[] {
    if (this.shownUsers.length === 0 && !this.peopleSearch.trim() && this.chat.users.length > 0) {
      this.shownUsers = this.chat.users;
    }
    return this.shownUsers;
  }

  toggle(username: string): void {
    if (this.picked.has(username)) {
      this.picked.delete(username);
    } else {
      this.picked.add(username);
    }
  }

  startDirect(person: ChatPerson): void {
    this.chat.create('DIRECT', [person.username], undefined, () => (this.showNew = false));
  }

  createGroup(): void {
    if (this.groupTitle.trim() && this.picked.size > 0) {
      this.chat.create('GROUP', [...this.picked], this.groupTitle.trim(), () => (this.showNew = false));
    }
  }

  openInfo(c: ChatConversation): void {
    if (c.kind !== 'GROUP') {
      return;
    }
    this.info = c;
    this.groupTitle = c.title;
    this.peopleSearch = '';
    this.picked = new Set(c.members.map((m) => m.username));
    if (c.canManage) {
      this.chat.loadUsers();
      this.filterPeople();
    }
  }

  saveGroup(): void {
    const c = this.info;
    if (c && this.groupTitle.trim() && this.picked.size > 0) {
      this.chat.updateGroup(c.id, this.groupTitle.trim(), [...this.picked], () => (this.info = undefined));
    }
  }

  leaveGroup(): void {
    const c = this.info;
    if (c && window.confirm(`Quitter le groupe « ${c.title} » ?\n\nVous ne verrez plus ses messages.`)) {
      this.chat.leaveGroup(c.id, () => (this.info = undefined));
    }
  }

  deleteGroup(): void {
    const c = this.info;
    if (c && window.confirm(`Supprimer le groupe « ${c.title} » et tous ses messages, pour tous les participants ?`)) {
      this.chat.deleteConversation(c.id, () => (this.info = undefined));
    }
  }
}
