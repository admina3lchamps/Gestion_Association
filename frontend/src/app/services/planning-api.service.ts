import { Injectable } from '@angular/core';
import { HttpClient, HttpErrorResponse, HttpResponse } from '@angular/common/http';
import { catchError, Observable, of, switchMap, throwError } from 'rxjs';
import { FavoriteKind, Favorites, OrganizationCustom, OrganizationIdentity, OrganizationIdentityResult, AvatarEntry, OwnChange } from '../models/planning.models';
import { AccountingEditor, AccountingAt, AccountingMergePlan, AccountingOverview, BureauLegacy, BureauMember } from '../models/planning.models';
import { TaskAttachments } from '../models/planning.models';
import { Photo, PhotoConfig, PhotoDetail, PhotoFacets, PhotoFilters, PhotoMemory, PhotoMonth, PhotoPage, PhotoTarget, PhotoUploadResult } from '../models/planning.models';
import {
  AdminAccount,
  AdminCategory,
  AppSettings,
  AppVersion,
  ChatAttachmentRequest,
  ChatConversation,
  ChatLinkTarget,
  ChatMessage,
  ChatMessagePage,
  ChatPerson,
  AssociationEvent,
  ChangeEntry,
  ActiveMessage,
  CrLink,
  PinnedCr,
  CommentTarget,
  ItemComment,
  TodoItem,
  ConnectedAccount,
  CurrentUser,
  ImportSummary,
  SharePointBackupStatus,
  AccountingExportStatus,
  SignInFailure,
  MyTasks,
  MailNotifications,
  UserProfile,
  ViewAsUser,
  MemberLinks,
  AdminMembers,
  OwnerOption,
  UserMessage,
  EditLock,
  LockType,
  Profile,
  PrivacyPurgeProposal,
  Season,
  DashboardResponse,
  EventColumn,
  PresenceThresholdOverride,
  MemberRow,
  PlanningTask,
  SharePointConfig,
  SharePointFolder,
  SharePointItem,
  Adherent,
  NoteSection,
  NotePage,
  StockItem,
  StockItemPayload,
  StockReferenceKind,
  FestivalEdition,
  FestivalParticipant,
  FestivalAdminCategory,
  FestivalAdminEntry,
  FestivalReferenceKind,
  GymActivity,
  GymActivityPayload,
  GymOverview,
  GymParticipantPayload,
  GymImportResult,
  PushPreferences,
  DeviceAppearance,
  Poll,
  PollEmailRecipients,
  PollEmailResult,
  PollType,
  PollVoteValue
} from '../models/planning.models';

/**
 * Tous les appels REST vers le serveur Spring Boot (préfixe `/api`), regroupés par fonctionnalité.
 *
 * Droits : les rôles sont cumulatifs (administrateur ⊃ bureau ⊃ membre de l'association). Les droits indiqués
 * ci-dessous (« Qui : … ») sont vérifiés par le serveur (SecurityConfig.java, puis contrôles plus fins dans les
 * services) ; l'interface masque simplement les actions non autorisées. En règle générale : lecture (GET) par
 * tous les membres, écriture par le bureau, sauf exceptions indiquées.
 *
 * Le jeton CSRF (cookie XSRF-TOKEN → en-tête X-XSRF-TOKEN) est ajouté automatiquement par HttpClient ;
 * une session expirée (401) recharge la page (auth.interceptor.ts).
 */
@Injectable({
  providedIn: 'root'
})
export class PlanningApiService {
  private readonly baseUrl = '/api';

  constructor(private http: HttpClient) {}

  // ===== Utilisateur connecté et profil affiché =====

  /** GET /api/me — utilisateur connecté et droits du profil affiché. Qui : toute personne connectée. */
  getMe(startup = false, device?: 'desktop' | 'mobile'): Observable<CurrentUser> {
    const params: string[] = [];
    if (startup) {
      params.push('startup=true');
    }
    if (device) {
      params.push(`device=${device}`);
    }
    return this.http.get<CurrentUser>(`${this.baseUrl}/me${params.length ? '?' + params.join('&') : ''}`);
  }

  /**
   * POST /api/me/view-as — voir l'application comme un admin, un membre du bureau ou un membre ;
   * avec `username` : comme cette personne précise (droits d'un membre, consultation seule).
   * Qui : comptes administrateurs (quel que soit le profil affiché).
   */
  setViewAs(profile: Profile, username?: string): Observable<CurrentUser> {
    return this.http.post<CurrentUser>(`${this.baseUrl}/me/view-as`, { profile, username: username ?? null });
  }

  /** GET /api/me/view-as/users — personnes proposées dans la liste « Vue : … ». Qui : comptes administrateurs. */
  getViewAsUsers(): Observable<ViewAsUser[]> {
    return this.http.get<ViewAsUser[]>(`${this.baseUrl}/me/view-as/users`);
  }

  // ===== Menu de l'utilisateur : version, « Mon compte », e-mails =====

  /**
   * GET /api/version — version de l'application (fenêtre « À propos »), environnement (« dev » : application de
   * développement, signalée par un bandeau), auteur et adresse https:// du code source (licence AGPL-3.0).
   * Qui : membres.
   */
  getVersion(): Observable<AppVersion> {
    return this.http.get<AppVersion>(`${this.baseUrl}/version`);
  }

  /** GET /api/me/profile — profil (image) de l'utilisateur connecté. Qui : membres. */
  getProfile(): Observable<UserProfile> {
    return this.http.get<UserProfile>(`${this.baseUrl}/me/profile`);
  }

  /** PUT /api/me/avatar — enregistre l'image du compte (data URL recadrée). Qui : membres. */
  setAvatar(image: string): Observable<UserProfile> {
    return this.http.put<UserProfile>(`${this.baseUrl}/me/avatar`, { image });
  }

  /** DELETE /api/me/avatar — retire l'image (les initiales sont affichées). Qui : membres. */
  removeAvatar(): Observable<UserProfile> {
    return this.http.delete<UserProfile>(`${this.baseUrl}/me/avatar`);
  }

  /** GET /api/avatars — annuaire des images de profil (noms affichés → image), sans les images. Qui : membres. */
  getAvatars(): Observable<AvatarEntry[]> {
    return this.http.get<AvatarEntry[]>(`${this.baseUrl}/avatars`);
  }

  /** Adresse de l'image d'un compte (GET /api/avatars/{id}) : elle change avec l'image, le navigateur la garde en cache. */
  avatarUrl(entry: AvatarEntry): string {
    return `${this.baseUrl}/avatars/${encodeURIComponent(entry.id)}?v=${encodeURIComponent(entry.v)}`;
  }

  /** GET /api/my-changes/last — ma dernière action encore annulable (null : aucune). Qui : membres. */
  getLastOwnChange(): Observable<OwnChange | null> {
    return this.http.get<OwnChange | null>(`${this.baseUrl}/my-changes/last`);
  }

  /** GET /api/my-changes/recent — mes dix dernières actions encore annulables. Qui : membres. */
  getRecentOwnChanges(): Observable<OwnChange[]> {
    return this.http.get<OwnChange[]>(`${this.baseUrl}/my-changes/recent`);
  }

  /** POST /api/my-changes/{id}/undo — annule une de mes actions des 24 dernières heures. Qui : son auteur. */
  undoOwnChange(id: number): Observable<{ undone: OwnChange; next: OwnChange | null }> {
    return this.http.post<{ undone: OwnChange; next: OwnChange | null }>(`${this.baseUrl}/my-changes/${id}/undo`, {});
  }

  /** GET /api/me/notifications — préférences d'e-mail récapitulatif. Qui : membres. */
  getNotifications(): Observable<MailNotifications> {
    return this.http.get<MailNotifications>(`${this.baseUrl}/me/notifications`);
  }

  /** PUT /api/me/notifications — fréquence des e-mails récapitulatifs (l'adresse e-mail n'est pas modifiable ici). Qui : membres. */
  updateNotifications(frequency: string): Observable<MailNotifications> {
    return this.http.put<MailNotifications>(`${this.baseUrl}/me/notifications`, { frequency });
  }

  /** POST /api/me/notifications/test — envoie un e-mail de test à soi-même. Qui : membres. */
  sendTestMail(): Observable<{ sentTo: string }> {
    return this.http.post<{ sentTo: string }>(`${this.baseUrl}/me/notifications/test`, {});
  }

  // ===== « Mes tâches » =====

  /** GET /api/me/tasks — tâches non terminées dont l'utilisateur est responsable (saison en cours). Qui : membres. */
  getMyTasks(): Observable<MyTasks> {
    return this.http.get<MyTasks>(`${this.baseUrl}/me/tasks`);
  }

  setMyTasksStartup(enabled: boolean): Observable<MyTasks> {
    return this.http.put<MyTasks>(`${this.baseUrl}/me/tasks/startup`, { enabled });
  }

  // ===== Paramètres de l'application et envois d'e-mails =====

  /** GET /api/settings — paramètres communs (seuils, apparence, onglets masqués…). Qui : membres. */
  getSettings(): Observable<AppSettings> {
    return this.http.get<AppSettings>(`${this.baseUrl}/settings`);
  }

  /** PUT /api/settings — modifie uniquement les champs fournis ; renvoie tous les paramètres. Qui : administrateurs. */
  updateSettings(settings: Partial<AppSettings>): Observable<AppSettings> {
    return this.http.put<AppSettings>(`${this.baseUrl}/settings`, settings);
  }

  /** GET /api/settings/organization — formulaire « Identité de l'association ». Qui : administrateurs. */
  getOrganizationIdentity(): Observable<OrganizationIdentity> {
    return this.http.get<OrganizationIdentity>(`${this.baseUrl}/settings/organization`);
  }

  /** PUT /api/settings/organization — textes de l'identité (champ absent : inchangé ; vide : configuration). Qui : administrateurs. */
  updateOrganizationIdentity(values: Partial<OrganizationCustom>): Observable<OrganizationIdentityResult> {
    return this.http.put<OrganizationIdentityResult>(`${this.baseUrl}/settings/organization`, values);
  }

  /** POST /api/settings/organization/logo (multipart) — logo de l'association, PNG ou JPEG de 1 Mo au plus. Qui : administrateurs. */
  uploadOrganizationLogo(file: Blob, name: string): Observable<OrganizationIdentityResult> {
    const form = new FormData();
    form.append('file', file, name);
    return this.http.post<OrganizationIdentityResult>(`${this.baseUrl}/settings/organization/logo`, form);
  }

  /** DELETE /api/settings/organization/logo — retour au logo d'origine. Qui : administrateurs. */
  removeOrganizationLogo(): Observable<OrganizationIdentityResult> {
    return this.http.delete<OrganizationIdentityResult>(`${this.baseUrl}/settings/organization/logo`);
  }

  // ===== Messagerie instantanée (tous les membres ; participation vérifiée par le serveur) =====

  /** GET /api/chat/conversations — conversations de la personne, avec dernier message et nombre de non lus. */
  getChatConversations(): Observable<ChatConversation[]> {
    return this.http.get<ChatConversation[]>(`${this.baseUrl}/chat/conversations`);
  }

  /** GET /api/chat/unread — nombre de messages non lus (pastille des menus). */
  getChatUnread(): Observable<{ total: number }> {
    return this.http.get<{ total: number }>(`${this.baseUrl}/chat/unread`);
  }

  /** GET /api/chat/users — personnes à qui écrire. */
  getChatUsers(): Observable<ChatPerson[]> {
    return this.http.get<ChatPerson[]>(`${this.baseUrl}/chat/users`);
  }

  /** POST /api/chat/conversations — conversation à deux (existante ou nouvelle) ou nouveau groupe. */
  openChatConversation(kind: 'DIRECT' | 'GROUP', members: string[], title?: string): Observable<ChatConversation> {
    return this.http.post<ChatConversation>(`${this.baseUrl}/chat/conversations`, { kind, members, title });
  }

  /** PUT /api/chat/conversations/{id} — nom et participants d'un groupe. Qui : la personne qui gère le groupe. */
  updateChatGroup(id: number, title: string, members: string[]): Observable<ChatConversation> {
    return this.http.put<ChatConversation>(`${this.baseUrl}/chat/conversations/${id}`, { title, members });
  }

  /**
   * DELETE /api/chat/conversations/{id} — conversation à deux : retirée de sa propre messagerie ; groupe : supprimé pour
   * tous par la personne qui le gère. Le fil commun ne se supprime pas.
   */
  deleteChatConversation(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/chat/conversations/${id}`);
  }

  /** POST /api/chat/conversations/{id}/leave — quitter un groupe. */
  leaveChatGroup(id: number): Observable<void> {
    return this.http.post<void>(`${this.baseUrl}/chat/conversations/${id}/leave`, {});
  }

  /** GET /api/chat/conversations/{id}/messages — derniers messages, précédents (before) ou nouveaux (after, from). */
  getChatMessages(id: number, range: { after?: number; before?: number; from?: number } = {}): Observable<ChatMessagePage> {
    const params: { [name: string]: string } = {};
    for (const [name, value] of Object.entries(range)) {
      if (value !== undefined) {
        params[name] = String(value);
      }
    }
    return this.http.get<ChatMessagePage>(`${this.baseUrl}/chat/conversations/${id}/messages`, { params });
  }

  /** GET /api/chat/links/{target} — choix de la saison ou cible d'un lien reçu. Qui : membres ayant accès à la messagerie. */
  getChatLinks(target: FavoriteKind, params: { seasonId?: number; id?: number }): Observable<ChatLinkTarget[]> {
    return this.http.get<ChatLinkTarget[]>(`${this.baseUrl}/chat/links/${target}`, { params });
  }

  /** POST /api/chat/conversations/{id}/messages — envoie un texte, une photo (adresse « data:image/… ») et / ou une pièce jointe. */
  sendChatMessage(id: number, body: string, image?: string, attachment?: ChatAttachmentRequest): Observable<ChatMessage> {
    return this.http.post<ChatMessage>(`${this.baseUrl}/chat/conversations/${id}/messages`, { body, image, attachment });
  }

  /** POST /api/chat/conversations/{id}/read — conversation lue jusqu'à ce message. */
  markChatRead(id: number, upTo: number): Observable<void> {
    return this.http.post<void>(`${this.baseUrl}/chat/conversations/${id}/read`, { upTo });
  }

  /** DELETE /api/chat/messages/{id} — supprime un message. Qui : son auteur (ou un administrateur dans « Association »). */
  deleteChatMessage(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/chat/messages/${id}`);
  }

  /** Adresse de la photo d'un message (GET /api/chat/messages/{id}/image). */
  chatImageUrl(messageId: number): string {
    return `${this.baseUrl}/chat/messages/${messageId}/image`;
  }

  /** POST /api/admin/report/run — envoie tout de suite le rapport hebdomadaire. Qui : administrateurs. */
  sendAdminReport(): Observable<{ sentTo: string[] }> {
    return this.http.post<{ sentTo: string[] }>(`${this.baseUrl}/admin/report/run`, {});
  }

  /** POST /api/admin/mail/run — envoie tout de suite les e-mails récapitulatifs à tous. Qui : administrateurs. */
  runMailNow(): Observable<{ sent: number; skipped: number; errors: number }> {
    return this.http.post<{ sent: number; skipped: number; errors: number }>(`${this.baseUrl}/admin/mail/run`, {});
  }

  // ===== Paramètres › Comptes et membres (administrateurs) =====

  /** GET /api/member-links — comptes connus et leur lien avec un membre. Qui : administrateurs. */
  getMemberLinks(): Observable<MemberLinks> {
    return this.http.get<MemberLinks>(`${this.baseUrl}/member-links`);
  }

  /**
   * PUT /api/member-links/{username} — relie le compte à la personne d'un membre de la saison en cours (`personId` d'un
   * `MemberChoice` ; null : pas membre de l'association) ; `displayName` : création d'un compte saisi à la main. Qui :
   * administrateurs. Jamais par le nom : un ancien corps `{ memberName }` est refusé (400).
   */
  setMemberLink(username: string, personId: number | null, displayName?: string): Observable<MemberLinks> {
    return this.http.put<MemberLinks>(`${this.baseUrl}/member-links/${encodeURIComponent(username)}`, { personId, displayName });
  }

  /** PUT /api/member-links/{username}/name — nom d'affichage (vide : nom Microsoft 365). Qui : administrateurs. */
  renameAccount(username: string, displayName: string): Observable<MemberLinks> {
    return this.http.put<MemberLinks>(`${this.baseUrl}/member-links/${encodeURIComponent(username)}/name`, { displayName });
  }

  /** PUT /api/member-links/{username}/email — adresse e-mail (vide : adresse Entra). Qui : administrateurs. */
  setAccountEmail(username: string, externalEmail: string): Observable<MemberLinks> {
    return this.http.put<MemberLinks>(
      `${this.baseUrl}/member-links/${encodeURIComponent(username)}/email`, { externalEmail });
  }

  /** DELETE /api/member-links/{username}/account — retire le compte de la liste. Qui : administrateurs. */
  deleteAccount(username: string): Observable<MemberLinks> {
    return this.http.delete<MemberLinks>(`${this.baseUrl}/member-links/${encodeURIComponent(username)}/account`);
  }

  /**
   * GET /api/admin/members?seasonId= — membres d'une saison (absente : celle d'aujourd'hui) : état, comptes reliés, poste
   * au bureau, ce dont chacun a la charge. Qui : administrateurs. Les écritures ci-dessous rendent la liste de la saison
   * du membre, à jour ; chacune est une action de l'Historique.
   */
  getAdminMembers(seasonId?: number | null): Observable<AdminMembers> {
    return this.http.get<AdminMembers>(`${this.baseUrl}/admin/members`, { params: seasonId ? { seasonId } : {} });
  }

  /**
   * PUT /api/admin/members/{id}/bureau — poste au bureau du membre : entrée (avec une fonction, null : aucune),
   * changement de fonction, sortie (`bureau` faux : la fonction est vidée). Saison modifiable (sinon 409).
   */
  setMemberBureau(id: number, bureau: boolean, fn: string | null): Observable<AdminMembers> {
    return this.http.put<AdminMembers>(`${this.baseUrl}/admin/members/${id}/bureau`, { bureau, function: fn });
  }

  /** GET /api/admin/members/bureau-legacy?seasonId= — rappel des anciennes fonctions des fiches adhérents (lecture seule). */
  getBureauLegacy(seasonId?: number | null): Observable<BureauLegacy> {
    return this.http.get<BureauLegacy>(`${this.baseUrl}/admin/members/bureau-legacy`, { params: seasonId ? { seasonId } : {} });
  }

  /** PUT /api/admin/members/bureau-legacy?seasonId= — masque (ou rétablit) ce rappel, pour toutes les saisons. */
  setBureauLegacyDismissed(dismissed: boolean, seasonId?: number | null): Observable<BureauLegacy> {
    return this.http.put<BureauLegacy>(`${this.baseUrl}/admin/members/bureau-legacy`, { dismissed },
      { params: seasonId ? { seasonId } : {} });
  }

  /** GET /api/members/bureau?seasonId= — membres du bureau de la saison, pour Espace bureau › Suivi. Qui : bureau. */
  getBureauTeam(seasonId?: number | null): Observable<BureauMember[]> {
    return this.http.get<BureauMember[]>(`${this.baseUrl}/members/bureau`, { params: seasonId ? { seasonId } : {} });
  }

  /** PUT /api/admin/members/{id}/inactive — désactive ou réactive le membre (il garde ce dont il a la charge). */
  setMemberInactive(id: number, inactive: boolean): Observable<AdminMembers> {
    return this.http.put<AdminMembers>(`${this.baseUrl}/admin/members/${id}/inactive`, { inactive });
  }

  /** POST /api/admin/members/{id}/transfer — passe tout ce dont il a la charge à un autre membre actif : tout, ou rien. */
  transferMemberCharge(id: number, toMemberId: number): Observable<AdminMembers> {
    return this.http.post<AdminMembers>(`${this.baseUrl}/admin/members/${id}/transfer`, { toMemberId });
  }

  /** POST /api/admin/members/{id}/replace — nouvel arrivant créé à sa place, qui reçoit sa charge ; l'ancien est désactivé. */
  replaceMember(id: number, name: string): Observable<AdminMembers> {
    return this.http.post<AdminMembers>(`${this.baseUrl}/admin/members/${id}/replace`, { name });
  }

  /** DELETE /api/admin/members/{id} — supprime un membre ajouté par erreur (ni charge, ni présence notée). */
  deleteAdminMember(id: number): Observable<AdminMembers> {
    return this.http.delete<AdminMembers>(`${this.baseUrl}/admin/members/${id}`);
  }

  /** DELETE /api/member-links/{username} — retire le lien avec un membre. Qui : administrateurs. */
  removeMemberLink(username: string): Observable<MemberLinks> {
    return this.http.delete<MemberLinks>(`${this.baseUrl}/member-links/${encodeURIComponent(username)}`);
  }

  // ===== Saisons et données de la saison =====

  /** GET /api/seasons — toutes les saisons (menu de choix de l'année). Qui : membres. */
  getSeasons(): Observable<Season[]> {
    return this.http.get<Season[]>(`${this.baseUrl}/seasons`);
  }

  /** DELETE /api/seasons/{id}?confirm= — supprime la saison et ses données (nom de la saison à confirmer). Qui : administrateurs. */
  deleteSeason(id: number, confirm: string): Observable<Season[]> {
    return this.http.delete<Season[]>(`${this.baseUrl}/seasons/${id}`, { params: { confirm } });
  }

  /** POST /api/seasons/next — prépare la saison suivante (copie de la dernière). Qui : administrateurs. */
  createNextSeason(): Observable<Season> {
    return this.http.post<Season>(`${this.baseUrl}/seasons/next`, null);
  }

  /** Fiches des saisons archivées à examiner, sans les valeurs à effacer. Qui : administrateurs. */
  previewPrivacyPurge(): Observable<PrivacyPurgeProposal[]> {
    return this.http.get<PrivacyPurgeProposal[]>(`${this.baseUrl}/admin/privacy-purge`);
  }

  /** Effacement définitif sur les seules fiches choisies dans l'aperçu. Qui : administrateurs. */
  purgePrivateData(tokens: string[]): Observable<{ purged: number }> {
    return this.http.post<{ purged: number }>(`${this.baseUrl}/admin/privacy-purge`, { tokens, confirm: true });
  }

  /**
   * GET /api/dashboard?seasonId= — toutes les données d'une saison (activités, tâches, présences, Administratif, Gantt).
   * Sans saison précisée, le serveur renvoie la saison en cours. Qui : membres.
   */
  getDashboard(seasonId?: number): Observable<DashboardResponse> {
    const params: Record<string, number> = seasonId ? { seasonId } : {};
    return this.http.get<DashboardResponse>(`${this.baseUrl}/dashboard`, { params });
  }

  // ===== Événements (activités) =====

  /**
   * POST /api/events?seasonId=&template= — crée une activité ; `template` : tâches créées automatiquement
   * (« reunion », « evenement » ou « aucun »). Qui : bureau.
   */
  createEvent(seasonId: number, event: Partial<AssociationEvent>, template = 'evenement'): Observable<AssociationEvent> {
    return this.http.post<AssociationEvent>(`${this.baseUrl}/events?seasonId=${seasonId}&template=${template}`, event);
  }

  /** PUT /api/events/{id} — modifie l'activité (les dates des tâches sont recalculées). Qui : bureau. */
  updateEvent(id: number, event: Partial<AssociationEvent>): Observable<AssociationEvent> {
    return this.http.put<AssociationEvent>(`${this.baseUrl}/events/${id}`, event);
  }

  /** PUT /api/events/{id}/presence-thresholds — surcharge les seuils ou les réinitialise. Qui : administrateurs. */
  updateEventPresenceThresholds(id: number, thresholds: PresenceThresholdOverride): Observable<EventColumn> {
    return this.http.put<EventColumn>(`${this.baseUrl}/events/${id}/presence-thresholds`, thresholds);
  }

  /** DELETE /api/events/{id} — supprime l'activité et ses tâches. Qui : bureau. */
  deleteEvent(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/events/${id}`);
  }

  /** POST /api/events/{id}/duplicate — copie l'activité avec toutes ses tâches. Qui : bureau. */
  duplicateEvent(id: number): Observable<AssociationEvent> {
    return this.http.post<AssociationEvent>(`${this.baseUrl}/events/${id}/duplicate`, {});
  }

  // ===== Tâches du planning =====

  /** POST /api/tasks — ajoute une tâche à une activité. Qui : membres. */
  createTask(task: Partial<PlanningTask>): Observable<PlanningTask> {
    return this.http.post<PlanningTask>(`${this.baseUrl}/tasks`, task);
  }

  /** PUT /api/tasks/{id} — modifie la tâche (date recalculée par le serveur). Qui : membres. */
  updateTask(id: number, task: Partial<PlanningTask>): Observable<PlanningTask> {
    return this.http.put<PlanningTask>(`${this.baseUrl}/tasks/${id}`, {
      ...task,
      clearFixedDate: !task.fixedDate
    });
  }

  /** DELETE /api/tasks/{id}. Qui : membres. */
  deleteTask(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/tasks/${id}`);
  }

  /** GET /api/tasks/{id}/attachments — pièces jointes de la tâche. Qui : membres. */
  taskAttachments(taskId: number): Observable<TaskAttachments> {
    return this.http.get<TaskAttachments>(`${this.baseUrl}/tasks/${taskId}/attachments`);
  }

  /**
   * POST /api/tasks/{id}/attachments (multipart) — photo, PDF ou document joint à la tâche (10 Mo, 5 par tâche ; type
   * reconnu par le serveur). Qui : membres, saison en cours.
   */
  addTaskAttachment(taskId: number, file: Blob, name: string): Observable<TaskAttachments> {
    const form = new FormData();
    form.append('file', file, name);
    return this.http.post<TaskAttachments>(`${this.baseUrl}/tasks/${taskId}/attachments`, form);
  }

  /**
   * GET /api/tasks/{id}/attachments/{attachmentId}/content — octets d'une pièce jointe, servie en téléchargement :
   * l'écran affiche la photo, ou enregistre le PDF ou le document. Qui : membres.
   */
  getTaskAttachment(taskId: number, attachmentId: number): Observable<Blob> {
    return this.http.get(`${this.baseUrl}/tasks/${taskId}/attachments/${attachmentId}/content`, { responseType: 'blob' });
  }

  /** DELETE /api/tasks/{id}/attachments/{attachmentId} — retire la pièce jointe (le fichier reste dans SharePoint). Qui : membres. */
  removeTaskAttachment(taskId: number, attachmentId: number): Observable<TaskAttachments> {
    return this.http.delete<TaskAttachments>(`${this.baseUrl}/tasks/${taskId}/attachments/${attachmentId}`);
  }

  // ===== Membres et présences =====

  /** POST /api/members?seasonId= — ajoute un membre ou un bénévole à la saison. Qui : bureau. */
  createMember(seasonId: number, member: Partial<MemberRow>): Observable<MemberRow> {
    return this.http.post<MemberRow>(`${this.baseUrl}/members`, member, { params: { seasonId } });
  }

  /** PUT /api/members/{id} — renomme le membre ou le participant. Qui : bureau. */
  updateMember(id: number, member: Partial<MemberRow>): Observable<MemberRow> {
    return this.http.put<MemberRow>(`${this.baseUrl}/members/${id}`, member);
  }

  /** DELETE /api/members/{id}. Qui : bureau. */
  deleteMember(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/members/${id}`);
  }

  /** PUT /api/attendances — présence d'un membre à une activité (« Présent », « Absent », « Peut-être » ou vide). Qui : membres. */
  updateAttendance(memberId: number, eventId: number, status: string): Observable<{ status: string }> {
    return this.http.put<{ status: string }>(`${this.baseUrl}/attendances`, { memberId, eventId, status });
  }

  // ===== Administratif (comptes en ligne et contacts) =====

  /** POST /api/admin-accounts — nouvelle entrée (la personne qui la crée en devient propriétaire). Qui : membres. */
  createAdminAccount(account: Partial<AdminAccount>): Observable<AdminAccount> {
    return this.http.post<AdminAccount>(`${this.baseUrl}/admin-accounts`, account);
  }

  /** PUT /api/admin-accounts/{id}. Qui : propriétaire de l'entrée, bureau (vérifié par le serveur). */
  updateAdminAccount(id: number, account: Partial<AdminAccount>): Observable<AdminAccount> {
    return this.http.put<AdminAccount>(`${this.baseUrl}/admin-accounts/${id}`, account);
  }

  /** DELETE /api/admin-accounts/{id}. Qui : bureau. */
  deleteAdminAccount(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/admin-accounts/${id}`);
  }

  /** PUT /api/admin-accounts/{id}/owner — attribue l'entrée à une personne (username vide : aucun propriétaire). Qui : administrateurs. */
  changeAdminOwner(id: number, owner: { username: string; displayName: string }): Observable<AdminAccount> {
    return this.http.put<AdminAccount>(`${this.baseUrl}/admin-accounts/${id}/owner`, owner);
  }

  /** GET /api/admin-accounts/owners — propriétaires possibles d'une entrée. Qui : administrateurs. */
  getAdminOwners(): Observable<OwnerOption[]> {
    return this.http.get<OwnerOption[]>(`${this.baseUrl}/admin-accounts/owners`);
  }

  /** GET /api/admin-categories — catégories (sous-onglets) de l'onglet Administratif, dans l'ordre. Qui : membres. */
  getAdminCategories(): Observable<AdminCategory[]> {
    return this.http.get<AdminCategory[]>(`${this.baseUrl}/admin-categories`);
  }

  /** POST /api/admin-categories — nouvelle catégorie (placée en dernier). Qui : bureau. */
  createAdminCategory(name: string): Observable<AdminCategory> {
    return this.http.post<AdminCategory>(`${this.baseUrl}/admin-categories`, { name });
  }

  /**
   * PUT /api/admin-categories/{id} — renomme (`name`) et/ou déplace (`displayOrder` : nouvelle position, 1 = première).
   * Qui : bureau.
   */
  updateAdminCategory(id: number, change: { name?: string; displayOrder?: number }): Observable<AdminCategory> {
    return this.http.put<AdminCategory>(`${this.baseUrl}/admin-categories/${id}`, change);
  }

  /** PUT /api/admin-categories/order — catégories dans l'ordre voulu (glisser-déposer), en une seule action. Qui : bureau. */
  reorderAdminCategories(ids: number[]): Observable<AdminCategory[]> {
    return this.http.put<AdminCategory[]>(`${this.baseUrl}/admin-categories/order`, { ids });
  }

  /** DELETE /api/admin-categories/{id} — uniquement une catégorie vide (sinon erreur 400 avec un message). Qui : bureau. */
  deleteAdminCategory(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/admin-categories/${id}`);
  }

  // ===== Onglet « À faire » =====

  /** GET /api/todos. Qui : membres. */
  getTodos(): Observable<TodoItem[]> {
    return this.http.get<TodoItem[]>(`${this.baseUrl}/todos`);
  }

  /** PUT /api/todos/order — ordre de la liste choisi par glisser-déposer. Qui : membres. */
  reorderTodos(ids: number[]): Observable<TodoItem[]> {
    return this.http.put<TodoItem[]>(`${this.baseUrl}/todos/order`, { ids });
  }

  /** POST /api/todos. Qui : membres. */
  createTodo(item: TodoItem): Observable<TodoItem> {
    return this.http.post<TodoItem>(`${this.baseUrl}/todos`, item);
  }

  /** PUT /api/todos/{id}. Qui : membres. */
  updateTodo(id: number, item: TodoItem): Observable<TodoItem> {
    return this.http.put<TodoItem>(`${this.baseUrl}/todos/${id}`, item);
  }

  /** DELETE /api/todos/{id}. Qui : bureau. */
  deleteTodo(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/todos/${id}`);
  }

  // ===== Onglet Notes (bloc-notes partagé multi-sections / multi-pages) =====

  /** GET /api/notes — toutes les sections et leurs pages. Qui : membres. */
  getNotes(): Observable<NoteSection[]> {
    return this.http.get<NoteSection[]>(`${this.baseUrl}/notes`);
  }

  /** PUT /api/notes/pages/order — pages d'un même niveau dans l'ordre voulu (glisser-déposer). Qui : membres. */
  reorderNotePages(sectionId: number, parentPageId: number | null, pageIds: number[]): Observable<NoteSection[]> {
    return this.http.put<NoteSection[]>(`${this.baseUrl}/notes/pages/order`, { sectionId, parentPageId, pageIds });
  }

  /** POST /api/notes/sections — crée une section. Qui : membres. */
  createNoteSection(payload: { name: string; color?: string }): Observable<NoteSection> {
    return this.http.post<NoteSection>(`${this.baseUrl}/notes/sections`, payload);
  }

  /** PUT /api/notes/sections/{id} — renomme ou recolore une section. Qui : membres. */
  updateNoteSection(id: number, payload: { name?: string; color?: string; displayOrder?: number }): Observable<NoteSection> {
    return this.http.put<NoteSection>(`${this.baseUrl}/notes/sections/${id}`, payload);
  }

  /** PUT /api/notes/sections/order — sections dans l'ordre voulu (glisser-déposer), en une seule action. Qui : membres. */
  reorderNoteSections(ids: number[]): Observable<NoteSection[]> {
    return this.http.put<NoteSection[]>(`${this.baseUrl}/notes/sections/order`, { ids });
  }

  /** DELETE /api/notes/sections/{id} — supprime la section et ses pages. Qui : bureau. */
  deleteNoteSection(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/notes/sections/${id}`);
  }

  /** POST /api/notes/pages — crée une page ou sous-page dans une section. Qui : membres. */
  createNotePage(payload: { sectionId: number; parentPageId?: number | null; title: string; body?: string }): Observable<NotePage> {
    return this.http.post<NotePage>(`${this.baseUrl}/notes/pages`, payload);
  }

  /** PUT /api/notes/pages/{id} — modifie le titre, le contenu, la page parente, la section ou l'ordre d'une page. Qui : membres. */
  updateNotePage(id: number, payload: {
    sectionId?: number;
    parentPageId?: number | null;
    clearParent?: boolean;
    title?: string;
    body?: string;
    displayOrder?: number;
  }): Observable<NotePage> {
    return this.http.put<NotePage>(`${this.baseUrl}/notes/pages/${id}`, payload);
  }

  /** DELETE /api/notes/pages/{id} — supprime une page. Qui : bureau. */
  deleteNotePage(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/notes/pages/${id}`);
  }

  // ===== Onglet Stocks (quantités, seuil « à racheter » et suivi des prêts) =====

  /** GET /api/stocks — tous les articles en stock. Qui : membres. */
  getStocks(): Observable<StockItem[]> {
    return this.http.get<StockItem[]>(`${this.baseUrl}/stocks`);
  }

  /**
   * GET /api/stocks/categories — catégories du stock dans l'ordre affiché : celles de la fenêtre « Catégories… », puis
   * celles que des articles portent sans y figurer. Qui : membres. Les trois écritures suivantes rendent cette liste.
   */
  getStockReferences(kind: StockReferenceKind): Observable<string[]> {
    return this.http.get<string[]>(`${this.baseUrl}/stocks/${kind}`);
  }

  saveStockReference(kind: StockReferenceKind, name: string, from?: string): Observable<string[]> {
    const url = `${this.baseUrl}/stocks/${kind}`;
    return from === undefined ? this.http.post<string[]>(url, { name })
      : this.http.put<string[]>(`${url}/rename`, { from, to: name });
  }

  deleteStockReference(kind: StockReferenceKind, name: string): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/stocks/${kind}`, { params: { name } });
  }

  // ===== Fête patronale (404 si l'espace n'est pas ouvert, sauf aux administrateurs) =====

  /** GET /api/festival/participants?seasonId=… — participants de l'édition et membres proposés. Qui : membres. */
  festivalParticipants(seasonId: number): Observable<FestivalEdition> {
    return this.http.get<FestivalEdition>(`${this.baseUrl}/festival/participants`, { params: { seasonId } });
  }

  /** POST /api/festival/participants (PUT …/{id} pour une modification). Qui : bureau. */
  saveFestivalParticipant(seasonId: number, entry: Omit<FestivalParticipant, 'id'>, id?: number): Observable<FestivalParticipant> {
    const url = `${this.baseUrl}/festival/participants`;
    const params = { seasonId };
    return id == null ? this.http.post<FestivalParticipant>(url, entry, { params })
      : this.http.put<FestivalParticipant>(`${url}/${id}`, entry, { params });
  }

  /** DELETE /api/festival/participants/{id}. Qui : bureau. */
  deleteFestivalParticipant(id: number, seasonId: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/festival/participants/${id}`, { params: { seasonId } });
  }

  /** GET /api/festival/organizations|roles — choix proposés aux participants, triés. Qui : membres. */
  getFestivalReferences(kind: FestivalReferenceKind): Observable<string[]> {
    return this.http.get<string[]>(`${this.baseUrl}/festival/${kind}`);
  }

  /** POST /api/festival/{kind} (ajout) ou PUT …/rename (renommage, répercuté sur les participants). Qui : bureau. */
  saveFestivalReference(kind: FestivalReferenceKind, name: string, from?: string): Observable<string[]> {
    const url = `${this.baseUrl}/festival/${kind}`;
    return from === undefined ? this.http.post<string[]>(url, { name })
      : this.http.put<string[]>(`${url}/rename`, { from, to: name });
  }

  /** DELETE /api/festival/{kind}?name=… — refusé (400) tant qu'un participant porte ce choix. Qui : bureau. */
  deleteFestivalReference(kind: FestivalReferenceKind, name: string): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/festival/${kind}`, { params: { name } });
  }

  /** GET /api/festival/stocks — articles du stock de la fête. Qui : membres. */
  getFestivalStocks(): Observable<StockItem[]> {
    return this.http.get<StockItem[]>(`${this.baseUrl}/festival/stocks`);
  }

  /** POST /api/festival/stocks — ajoute un article. Qui : membres. */
  createFestivalStockItem(payload: StockItemPayload): Observable<StockItem> {
    return this.http.post<StockItem>(`${this.baseUrl}/festival/stocks`, payload);
  }

  /** PUT /api/festival/stocks/{id} — modifie un article. Qui : membres. */
  updateFestivalStockItem(id: number, payload: StockItemPayload): Observable<StockItem> {
    return this.http.put<StockItem>(`${this.baseUrl}/festival/stocks/${id}`, payload);
  }

  /** DELETE /api/festival/stocks/{id}. Qui : bureau. */
  deleteFestivalStockItem(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/festival/stocks/${id}`);
  }

  /** PUT /api/festival/stocks/order — ordre choisi par glisser-déposer. Qui : membres. */
  reorderFestivalStocks(ids: number[]): Observable<StockItem[]> {
    return this.http.put<StockItem[]>(`${this.baseUrl}/festival/stocks/order`, { ids });
  }

  /** GET /api/festival/stocks/export — classeur Excel du stock de la fête (téléchargement direct). Qui : bureau. */
  readonly festivalStocksExportUrl = `${this.baseUrl}/festival/stocks/export`;

  /** GET /api/festival/stocks/categories — catégories du stock de la fête, dans l'ordre affiché. Qui : membres. */
  getFestivalStockCategories(): Observable<string[]> {
    return this.http.get<string[]>(`${this.baseUrl}/festival/stocks/categories`);
  }

  /** POST /api/festival/stocks/categories — ajoute une catégorie, à la fin. Qui : membres. */
  addFestivalStockCategory(name: string): Observable<string[]> {
    return this.http.post<string[]>(`${this.baseUrl}/festival/stocks/categories`, { name });
  }

  /** PUT /api/festival/stocks/categories/rename — ses articles suivent. Qui : membres. */
  renameFestivalStockCategory(from: string, to: string): Observable<string[]> {
    return this.http.put<string[]>(`${this.baseUrl}/festival/stocks/categories/rename`, { from, to });
  }

  /** PUT /api/festival/stocks/categories/order. Qui : membres. */
  reorderFestivalStockCategories(names: string[]): Observable<string[]> {
    return this.http.put<string[]>(`${this.baseUrl}/festival/stocks/categories/order`, { names });
  }

  /** DELETE /api/festival/stocks/categories?name=… — catégorie sans article. Qui : bureau. */
  deleteFestivalStockCategory(name: string): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/festival/stocks/categories`, { params: { name } });
  }

  /** GET /api/festival/administrative — fiches de l'Administratif de la fête. Qui : membres. */
  getFestivalAdminEntries(): Observable<FestivalAdminEntry[]> {
    return this.http.get<FestivalAdminEntry[]>(`${this.baseUrl}/festival/administrative`);
  }

  /** POST /api/festival/administrative — la personne devient propriétaire de la fiche. Qui : membres. */
  createFestivalAdminEntry(entry: Partial<FestivalAdminEntry>): Observable<FestivalAdminEntry> {
    return this.http.post<FestivalAdminEntry>(`${this.baseUrl}/festival/administrative`, entry);
  }

  /** PUT /api/festival/administrative/{id}. Qui : propriétaire, bureau et administrateurs (409 si verrouillée). */
  updateFestivalAdminEntry(id: number, entry: Partial<FestivalAdminEntry>): Observable<FestivalAdminEntry> {
    return this.http.put<FestivalAdminEntry>(`${this.baseUrl}/festival/administrative/${id}`, entry);
  }

  /** DELETE /api/festival/administrative/{id}. Qui : bureau. */
  deleteFestivalAdminEntry(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/festival/administrative/${id}`);
  }

  /** PUT /api/festival/administrative/{id}/owner — username vide : aucun propriétaire. Qui : administrateurs. */
  changeFestivalAdminOwner(id: number, owner: { username: string; displayName: string }): Observable<FestivalAdminEntry> {
    return this.http.put<FestivalAdminEntry>(`${this.baseUrl}/festival/administrative/${id}/owner`, owner);
  }

  /** GET /api/festival/administrative/owners — propriétaires possibles. Qui : administrateurs. */
  getFestivalAdminOwners(): Observable<OwnerOption[]> {
    return this.http.get<OwnerOption[]>(`${this.baseUrl}/festival/administrative/owners`);
  }

  /** GET /api/festival/administrative/categories — dans l'ordre choisi par le bureau. Qui : membres. */
  getFestivalAdminCategories(): Observable<FestivalAdminCategory[]> {
    return this.http.get<FestivalAdminCategory[]>(`${this.baseUrl}/festival/administrative/categories`);
  }

  /** POST /api/festival/administrative/categories. Qui : bureau. */
  createFestivalAdminCategory(name: string): Observable<FestivalAdminCategory> {
    return this.http.post<FestivalAdminCategory>(`${this.baseUrl}/festival/administrative/categories`, { name });
  }

  /** PUT /api/festival/administrative/categories/{id} — renommage. Qui : bureau. */
  updateFestivalAdminCategory(id: number, change: { name?: string; displayOrder?: number }): Observable<FestivalAdminCategory> {
    return this.http.put<FestivalAdminCategory>(`${this.baseUrl}/festival/administrative/categories/${id}`, change);
  }

  /** PUT /api/festival/administrative/categories/order. Qui : bureau. */
  reorderFestivalAdminCategories(ids: number[]): Observable<FestivalAdminCategory[]> {
    return this.http.put<FestivalAdminCategory[]>(`${this.baseUrl}/festival/administrative/categories/order`, { ids });
  }

  /** DELETE /api/festival/administrative/categories/{id} — catégorie vide, jamais la dernière. Qui : bureau. */
  deleteFestivalAdminCategory(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/festival/administrative/categories/${id}`);
  }

  getStockCategories(): Observable<string[]> {
    return this.http.get<string[]>(`${this.baseUrl}/stocks/categories`);
  }

  /** POST /api/stocks/categories — ajoute une catégorie, à la fin. Qui : membres. */
  addStockCategory(name: string): Observable<string[]> {
    return this.http.post<string[]>(`${this.baseUrl}/stocks/categories`, { name });
  }

  /** PUT /api/stocks/categories/rename — renomme une catégorie ; ses articles suivent. Qui : membres. */
  renameStockCategory(from: string, to: string): Observable<string[]> {
    return this.http.put<string[]>(`${this.baseUrl}/stocks/categories/rename`, { from, to });
  }

  /** PUT /api/stocks/categories/order — catégories dans l'ordre voulu (glisser-déposer). Qui : membres. */
  reorderStockCategories(names: string[]): Observable<string[]> {
    return this.http.put<string[]>(`${this.baseUrl}/stocks/categories/order`, { names });
  }

  /** DELETE /api/stocks/categories?name=… — supprime une catégorie sans article. Qui : bureau. */
  deleteStockCategory(name: string): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/stocks/categories?name=${encodeURIComponent(name)}`);
  }

  /** PUT /api/stocks/order — ordre de la liste choisi par glisser-déposer. Qui : membres. */
  reorderStocks(ids: number[]): Observable<StockItem[]> {
    return this.http.put<StockItem[]>(`${this.baseUrl}/stocks/order`, { ids });
  }

  /** POST /api/stocks — ajoute un article. Qui : membres. */
  createStockItem(payload: StockItemPayload): Observable<StockItem> {
    return this.http.post<StockItem>(`${this.baseUrl}/stocks`, payload);
  }

  /** PUT /api/stocks/{id} — modifie un article ou son prêt. Qui : membres. */
  updateStockItem(id: number, payload: StockItemPayload): Observable<StockItem> {
    return this.http.put<StockItem>(`${this.baseUrl}/stocks/${id}`, payload);
  }

  /** DELETE /api/stocks/{id} — supprime un article. Qui : bureau. */
  deleteStockItem(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/stocks/${id}`);
  }

  /** GET /api/stocks/export — classeur Excel du stock (téléchargement direct). Qui : bureau. */
  readonly stocksExportUrl = `${this.baseUrl}/stocks/export`;

  /** POST /api/stocks/export/sharepoint — dépose le classeur Excel dans le dossier SharePoint « Stocks ». Qui : bureau. */
  exportStocksToSharePoint(): Observable<{ name: string; folder: string; webUrl?: string | null }> {
    return this.http.post<{ name: string; folder: string; webUrl?: string | null }>(`${this.baseUrl}/stocks/export/sharepoint`, {});
  }

  // ===== Notifications de l'application Android =====

  /** GET /api/me/notifications/push — types de notification activés. Qui : membres. */
  getPushPreferences(): Observable<PushPreferences> {
    return this.http.get<PushPreferences>(`${this.baseUrl}/me/notifications/push`);
  }

  /** PUT /api/me/notifications/push — types de notification désactivés. */
  updatePushPreferences(disabledKinds: string[]): Observable<PushPreferences> {
    return this.http.put<PushPreferences>(`${this.baseUrl}/me/notifications/push`, { disabledKinds });
  }

  /** POST /api/me/notifications/devices — enregistre l'appareil Android (jeton connu de lui seul). */
  registerPushDevice(token: string, label: string): Observable<PushPreferences> {
    return this.http.post<PushPreferences>(`${this.baseUrl}/me/notifications/devices`, { token, label });
  }

  /** POST /api/me/notifications/devices/unregister — retire l'appareil. */
  unregisterPushDevice(token: string): Observable<PushPreferences> {
    return this.http.post<PushPreferences>(`${this.baseUrl}/me/notifications/devices/unregister`, { token });
  }

  // ===== Onglet Gym (participants, paiements, séances, compte) — bureau uniquement =====

  /** GET /api/gym/activities — activités et ordre d'affichage. Qui : bureau. */
  getGymActivities(): Observable<GymActivity[]> {
    return this.http.get<GymActivity[]>(`${this.baseUrl}/gym/activities`);
  }

  createGymActivity(payload: GymActivityPayload): Observable<GymActivity> {
    return this.http.post<GymActivity>(`${this.baseUrl}/gym/activities`, payload);
  }

  updateGymActivity(id: number, payload: GymActivityPayload): Observable<GymActivity> {
    return this.http.put<GymActivity>(`${this.baseUrl}/gym/activities/${id}`, payload);
  }

  deleteGymActivity(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/gym/activities/${id}`);
  }

  /** GET /api/gym — tout l'onglet pour la saison et l'activité. Qui : bureau. */
  getGym(seasonId?: number, activityId?: number): Observable<GymOverview> {
    return this.http.get<GymOverview>(`${this.baseUrl}/gym`, { params: this.gymParams(seasonId, activityId) });
  }

  /** GET /api/gym/export — classeur Excel de la saison (téléchargement direct). Qui : bureau. */
  gymExportUrl(seasonId?: number, activityId?: number): string {
    const query = new URLSearchParams(this.gymParams(seasonId, activityId)).toString();
    return `${this.baseUrl}/gym/export${query ? `?${query}` : ''}`;
  }

  createGymParticipant(payload: GymParticipantPayload, activityId?: number): Observable<GymOverview> {
    return this.http.post<GymOverview>(`${this.baseUrl}/gym/participants`, payload, {
      params: this.gymParams(undefined, activityId)
    });
  }

  updateGymParticipant(id: number, payload: GymParticipantPayload, activityId?: number): Observable<GymOverview> {
    return this.http.put<GymOverview>(`${this.baseUrl}/gym/participants/${id}`, payload, {
      params: this.gymParams(undefined, activityId)
    });
  }

  deleteGymParticipant(id: number, activityId?: number): Observable<GymOverview> {
    return this.http.delete<GymOverview>(`${this.baseUrl}/gym/participants/${id}`, {
      params: this.gymParams(undefined, activityId)
    });
  }

  addGymPayment(participantId: number, payload: { paidOn: string | null; amount: number; mode: string; note: string },
                activityId?: number): Observable<GymOverview> {
    return this.http.post<GymOverview>(`${this.baseUrl}/gym/participants/${participantId}/payments`, payload, {
      params: this.gymParams(undefined, activityId)
    });
  }

  deleteGymPayment(id: number, activityId?: number): Observable<GymOverview> {
    return this.http.delete<GymOverview>(`${this.baseUrl}/gym/payments/${id}`, {
      params: this.gymParams(undefined, activityId)
    });
  }

  createGymSession(payload: { seasonId?: number; sessionDate: string; label: string; cancelled: boolean; note: string },
                   activityId?: number): Observable<GymOverview> {
    return this.http.post<GymOverview>(`${this.baseUrl}/gym/sessions`, payload, {
      params: this.gymParams(undefined, activityId)
    });
  }

  /** POST /api/gym/sessions/series — une séance par semaine entre deux dates. */
  createGymSessionSeries(payload: { seasonId?: number; from: string; to: string; label: string },
                         activityId?: number): Observable<GymOverview> {
    return this.http.post<GymOverview>(`${this.baseUrl}/gym/sessions/series`, payload, {
      params: this.gymParams(undefined, activityId)
    });
  }

  updateGymSession(id: number, payload: { sessionDate: string; label: string; cancelled: boolean; note: string },
                   activityId?: number): Observable<GymOverview> {
    return this.http.put<GymOverview>(`${this.baseUrl}/gym/sessions/${id}`, payload, {
      params: this.gymParams(undefined, activityId)
    });
  }

  deleteGymSession(id: number, activityId?: number): Observable<GymOverview> {
    return this.http.delete<GymOverview>(`${this.baseUrl}/gym/sessions/${id}`, {
      params: this.gymParams(undefined, activityId)
    });
  }

  /** POST /api/gym/import (multipart) — liste des participants (classeur Excel ou CSV). */
  importGymFile(seasonId: number | undefined, activityId: number | undefined, file: File): Observable<GymImportResult> {
    const form = new FormData();
    form.append('file', file, file.name);
    if (seasonId) {
      form.append('seasonId', String(seasonId));
    }
    if (activityId != null) {
      form.append('activityId', String(activityId));
    }
    return this.http.post<GymImportResult>(`${this.baseUrl}/gym/import`, form);
  }

  private gymParams(seasonId?: number, activityId?: number): Record<string, string> {
    const params: Record<string, string> = {};
    if (seasonId != null) {
      params['seasonId'] = String(seasonId);
    }
    if (activityId != null) {
      params['activityId'] = String(activityId);
    }
    return params;
  }

  // ===== Onglet Sondages (dates de réunion et votes rapides) =====

  /** GET /api/polls — tous les sondages et leurs votes. Qui : membres. */
  getPolls(seasonId?: number): Observable<Poll[]> {
    return this.http.get<Poll[]>(`${this.baseUrl}/polls`, { params: seasonId ? { seasonId } : {} });
  }

  /** POST /api/polls — crée un sondage. Qui : membres. */
  createPoll(payload: {
    title: string;
    description?: string;
    pollType: PollType;
    allowMultiple: boolean;
    options: { label: string; optionDate?: string | null }[];
  }, seasonId?: number): Observable<Poll> {
    return this.http.post<Poll>(`${this.baseUrl}/polls`, payload, { params: seasonId ? { seasonId } : {} });
  }

  /** PUT /api/polls/{id} — modifie le sondage ou ajoute des propositions. Qui : auteur ou bureau. */
  updatePoll(id: number, payload: {
    title?: string;
    description?: string;
    allowMultiple?: boolean;
    newOptions?: { label: string; optionDate?: string | null }[];
  }): Observable<Poll> {
    return this.http.put<Poll>(`${this.baseUrl}/polls/${id}`, payload);
  }

  /** POST /api/polls/{id}/vote — enregistre ou retire sa réponse sur une proposition. Qui : membres. */
  votePoll(pollId: number, optionId: number, voteValue: PollVoteValue | 'NONE'): Observable<Poll> {
    return this.http.post<Poll>(`${this.baseUrl}/polls/${pollId}/vote`, { optionId, voteValue });
  }

  /** PUT /api/polls/{id}/status — clôture (avec option retenue éventuelle) ou rouvre un sondage. Qui : auteur ou bureau. */
  updatePollStatus(pollId: number, closed: boolean, winningOptionId?: number | null): Observable<Poll> {
    return this.http.put<Poll>(`${this.baseUrl}/polls/${pollId}/status`, { closed, winningOptionId: winningOptionId ?? null });
  }

  /** DELETE /api/polls/{id} — supprime un sondage. Qui : auteur ou bureau. */
  deletePoll(pollId: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/polls/${pollId}`);
  }

  /** GET /api/polls/email-recipients — nombre de membres ayant une adresse e-mail enregistrée. Qui : membres. */
  getPollEmailRecipients(): Observable<PollEmailRecipients> {
    return this.http.get<PollEmailRecipients>(`${this.baseUrl}/polls/email-recipients`);
  }

  /** POST /api/polls/{id}/email/test — même e-mail, envoyé uniquement à soi-même. Qui : bureau. */
  sendPollTestEmail(pollId: number, message?: string): Observable<{ sentTo: string }> {
    return this.http.post<{ sentTo: string }>(`${this.baseUrl}/polls/${pollId}/email/test`, { message: message ?? '' });
  }

  /** POST /api/polls/{id}/email — envoie le sondage par e-mail à tous les membres. Qui : auteur ou bureau. */
  sendPollEmail(pollId: number, message?: string): Observable<PollEmailResult> {
    return this.http.post<PollEmailResult>(`${this.baseUrl}/polls/${pollId}/email`, { message: message ?? '' });
  }

  /** PUT /api/me/appearance — enregistre le thème personnel de l'utilisateur pour ordinateur ou smartphone. Qui : membres. */
  setMyAppearance(device: 'desktop' | 'mobile', appearance: DeviceAppearance | null): Observable<{
    desktop: DeviceAppearance | null;
    mobile: DeviceAppearance | null;
  }> {
    return this.http.put<{ desktop: DeviceAppearance | null; mobile: DeviceAppearance | null }>(
      `${this.baseUrl}/me/appearance`,
      { device, appearance }
    );
  }

  /** POST /api/me/accounts/switch — passe instantanément à un autre compte déjà connecté sur cet appareil. Qui : membres. */
  switchAccount(username?: string): Observable<CurrentUser & { redirect?: string }> {
    return this.http.post<CurrentUser & { redirect?: string }>(`${this.baseUrl}/me/accounts/switch`, username ? { username } : {});
  }

  /** Oublie un autre compte de cet appareil et rend les comptes restants. Qui : membres. */
  removeAccount(username: string, currentUsername: string): Observable<ConnectedAccount[]> {
    return this.http.post<ConnectedAccount[]>(`${this.baseUrl}/me/accounts/remove`, { username, currentUsername });
  }

  /** POST /logout — ferme la session (et oublie les comptes mémorisés sur l'appareil). */
  logout(): Observable<unknown> {
    return this.http.post('/logout', null, { responseType: 'text' });
  }

  // ===== Onglet CR (liens vers les comptes rendus) =====

  /** GET /api/cr-links. Qui : membres. */
  getCrLinks(seasonId?: number): Observable<CrLink[]> {
    return this.http.get<CrLink[]>(`${this.baseUrl}/cr-links`, { params: seasonId ? { seasonId } : {} });
  }

  /** POST /api/cr-links. Qui : bureau. */
  createCrLink(link: CrLink, seasonId?: number): Observable<CrLink> {
    return this.http.post<CrLink>(`${this.baseUrl}/cr-links`, link, { params: seasonId ? { seasonId } : {} });
  }

  /** GET /api/cr-links/pinned : compte rendu épinglé (null : aucun, réponse 204). Qui : membres. */
  getPinnedCr(): Observable<PinnedCr | null> {
    return this.http.get<PinnedCr | null>(`${this.baseUrl}/cr-links/pinned`);
  }

  /** PUT /api/cr-links/{id}/pin : épingle ce compte rendu à la place de l'autre ; `notify` : prévenir les membres. Qui : bureau. */
  pinCr(id: number, notify: boolean): Observable<PinnedCr> {
    return this.http.put<PinnedCr>(`${this.baseUrl}/cr-links/${id}/pin`, { notify });
  }

  /** DELETE /api/cr-links/{id}/pin : retire l'épingle. Qui : bureau. */
  unpinCr(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/cr-links/${id}/pin`);
  }

  /** POST /api/cr-links/pinned/{pinId}/dismiss : ferme le bandeau de l'Accueil pour soi. Qui : membres. */
  dismissPinnedCr(pinId: number): Observable<void> {
    return this.http.post<void>(`${this.baseUrl}/cr-links/pinned/${pinId}/dismiss`, null);
  }

  /** PUT /api/cr-links/{id}. Qui : bureau. */
  updateCrLink(id: number, link: CrLink): Observable<CrLink> {
    return this.http.put<CrLink>(`${this.baseUrl}/cr-links/${id}`, link);
  }

  /** DELETE /api/cr-links/{id}. Qui : bureau. */
  deleteCrLink(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/cr-links/${id}`);
  }

  // ===== Commentaires (tâches, « À faire », Administratif) : chaque opération renvoie la liste à jour =====

  /** POST /api/comments. Qui : membres (droits vérifiés selon l'élément commenté). */
  addComment(targetType: CommentTarget, targetId: number, body: string): Observable<ItemComment[]> {
    return this.http.post<ItemComment[]>(`${this.baseUrl}/comments`, { targetType, targetId, body });
  }

  /** PUT /api/comments/{id}. Qui : auteur du commentaire (vérifié par le serveur). */
  updateComment(id: number, body: string): Observable<ItemComment[]> {
    return this.http.put<ItemComment[]>(`${this.baseUrl}/comments/${id}`, { body });
  }

  /** DELETE /api/comments/{id}. Qui : auteur du commentaire ou bureau (vérifié par le serveur). */
  deleteComment(id: number): Observable<ItemComment[]> {
    return this.http.delete<ItemComment[]>(`${this.baseUrl}/comments/${id}`);
  }

  // ===== Messages du bureau aux utilisateurs =====

  /** GET /api/messages/active — messages affichés aujourd'hui (fenêtre à l'ouverture, message épinglé). Qui : membres. */
  getActiveMessages(): Observable<ActiveMessage[]> {
    return this.http.get<ActiveMessage[]>(`${this.baseUrl}/messages/active`);
  }

  /** POST /api/messages/{id}/dismiss?kind= — 'popup' (« Ne plus afficher ») ou 'pinned' (message épinglé fermé). Qui : membres. */
  dismissMessage(id: number, kind: 'popup' | 'pinned'): Observable<void> {
    return this.http.post<void>(`${this.baseUrl}/messages/${id}/dismiss`, null, { params: { kind } });
  }

  /** GET /api/messages/inbox — historique personnel : messages déjà parus (même terminés), sauf ceux effacés. Qui : membres. */
  getMessageInbox(): Observable<ActiveMessage[]> {
    return this.http.get<ActiveMessage[]>(`${this.baseUrl}/messages/inbox`);
  }

  /** DELETE /api/messages/inbox/{id} — efface un message de son historique. Qui : membres. */
  deleteInboxMessage(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/messages/inbox/${id}`);
  }

  /** DELETE /api/messages/inbox — efface tout son historique. Qui : membres. */
  clearMessageInbox(): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/messages/inbox`);
  }

  /** GET /api/messages — tous les messages (gestion). Qui : bureau. */
  getMessages(): Observable<UserMessage[]> {
    return this.http.get<UserMessage[]>(`${this.baseUrl}/messages`);
  }

  /** POST /api/messages. Qui : bureau. */
  createMessage(message: UserMessage): Observable<UserMessage> {
    return this.http.post<UserMessage>(`${this.baseUrl}/messages`, message);
  }

  /** PUT /api/messages/{id}. Qui : bureau. */
  updateMessage(id: number, message: UserMessage): Observable<UserMessage> {
    return this.http.put<UserMessage>(`${this.baseUrl}/messages/${id}`, message);
  }

  /** DELETE /api/messages/{id}. Qui : bureau. */
  deleteMessage(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/messages/${id}`);
  }

  /** GET /api/messages/email/recipients — nombre de destinataires et membres sans adresse. Qui : bureau. */
  getBureauEmailRecipients(): Observable<{ count: number; withoutEmail: string[] }> {
    return this.http.get<{ count: number; withoutEmail: string[] }>(`${this.baseUrl}/messages/email/recipients`);
  }

  /**
   * POST /api/messages/email (multipart) — e-mail du bureau à tous les membres, avec pièces jointes de l'appareil
   * (`files`) et fichiers SharePoint (`sharePointIds`, joints ou envoyés sous forme de lien). Qui : bureau.
   */
  sendBureauEmail(subject: string, body: string, files: File[], sharePointIds: string[]):
      Observable<{ sent: number; attachments: number; linkedFiles: string[] }> {
    const form = new FormData();
    form.append('subject', subject);
    form.append('body', body);
    // Message mis en forme (HTML nettoyé par le serveur)
    form.append('html', 'true');
    files.forEach((f) => form.append('files', f, f.name));
    sharePointIds.forEach((id) => form.append('sharePointIds', id));
    return this.http.post<{ sent: number; attachments: number; linkedFiles: string[] }>(`${this.baseUrl}/messages/email`, form);
  }

  // ===== Historique des modifications (administrateurs) =====

  /** GET /api/changes?limit= — dernières modifications, de la plus récente à la plus ancienne. Qui : administrateurs. */
  getChanges(limit = 200): Observable<ChangeEntry[]> {
    return this.http.get<ChangeEntry[]>(`${this.baseUrl}/changes`, { params: { limit } });
  }

  /** Administrateurs : effet net du retour à l'heure de Paris choisie, sans écriture. */
  previewRestore(at: string): Observable<import('./change-history.service').RestorePreview> {
    return this.http.post<import('./change-history.service').RestorePreview>(`${this.baseUrl}/changes/restore/preview`, { at });
  }

  /** Administrateurs : valider cet aperçu précis ; jamais d'option pour écraser un conflit. */
  restoreChanges(at: string, token: string): Observable<ChangeEntry> {
    return this.http.post<ChangeEntry>(`${this.baseUrl}/changes/restore`, { at, token, confirm: true });
  }

  /**
   * POST /api/changes/{id}/undo?force= — annule une modification. Erreur 409 avec `conflicts` si les données ont
   * changé depuis ; `force` = true pour annuler quand même. Qui : administrateurs.
   */
  undoChange(id: number, force = false): Observable<ChangeEntry> {
    return this.http.post<ChangeEntry>(`${this.baseUrl}/changes/${id}/undo`, null, { params: { force } });
  }

  // ===== Verrous d'édition (fiche détaillée ouverte) =====

  /** GET /api/locks — lignes en cours d'édition (par soi-même : `mine`). Qui : membres. */
  getLocks(): Observable<EditLock[]> {
    return this.http.get<EditLock[]>(`${this.baseUrl}/locks`);
  }

  /**
   * PUT /api/locks/{type}/{id} — pose ou renouvelle le verrou (il expire sans renouvellement) ;
   * erreur 409 (`lockedBy`) si une autre personne édite la ligne. Qui : personnes pouvant modifier la ligne.
   */
  acquireLock(type: LockType, id: number): Observable<EditLock> {
    return this.http.put<EditLock>(`${this.baseUrl}/locks/${type}/${id}`, null);
  }

  /** DELETE /api/locks/{type}/{id} — libère le verrou (voir aussi DetailService.releaseDetailLockOnExit). Qui : membres. */
  releaseLock(type: LockType, id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/locks/${type}/${id}`);
  }

  // ===== Sauvegarde complète (administrateurs) =====

  /**
   * POST /api/backup/export — fichier de sauvegarde (JSON) et son nom (en-tête Content-Disposition). Par POST : un simple
   * lien vers cette adresse ne télécharge pas les données. Qui : administrateurs.
   */
  exportBackup(): Observable<HttpResponse<Blob>> {
    return this.http.post(`${this.baseUrl}/backup/export`, null, { observe: 'response', responseType: 'blob' });
  }

  /** POST /api/backup/import — remplace TOUTES les données par la sauvegarde. Qui : administrateurs. */
  importBackup(file: unknown): Observable<ImportSummary> {
    return this.http.post<ImportSummary>(`${this.baseUrl}/backup/import`, file);
  }

  /** GET /api/backup/sharepoint — état de la sauvegarde quotidienne dans SharePoint. Qui : administrateurs. */
  sharePointBackupStatus(): Observable<SharePointBackupStatus> {
    return this.http.get<SharePointBackupStatus>(`${this.baseUrl}/backup/sharepoint`);
  }

  /**
   * POST /api/backup/sharepoint — dépose maintenant la sauvegarde dans SharePoint et rend l'état mis à jour ; erreur 400
   * (SharePoint non configuré, dépôt déjà en cours) ou 502 (dépôt impossible), avec un message. Qui : administrateurs.
   */
  backupToSharePoint(): Observable<SharePointBackupStatus> {
    return this.http.post<SharePointBackupStatus>(`${this.baseUrl}/backup/sharepoint`, null);
  }

  /** GET /api/backup/accounting-export — état de l'export planifié de la comptabilité dans SharePoint. Qui : administrateurs. */
  accountingExportStatus(): Observable<AccountingExportStatus> {
    return this.http.get<AccountingExportStatus>(`${this.baseUrl}/backup/accounting-export`);
  }

  /**
   * POST /api/backup/accounting-export — dépose maintenant le classeur complet de la comptabilité dans SharePoint et rend
   * l'état mis à jour ; erreur 400 (comptabilité vide, SharePoint non configuré, dépôt déjà en cours) ou 502 (dépôt
   * impossible), avec un message. Qui : administrateurs.
   */
  exportAccountingToSharePoint(): Observable<AccountingExportStatus> {
    return this.http.post<AccountingExportStatus>(`${this.baseUrl}/backup/accounting-export`, null);
  }

  // ===== Connexions échouées (Administration › Sécurité) =====

  /** GET /api/admin/sign-in-failures — le journal, de la plus récente à la plus ancienne. Qui : administrateurs. */
  signInFailures(): Observable<SignInFailure[]> {
    return this.http.get<SignInFailure[]>(`${this.baseUrl}/admin/sign-in-failures`);
  }

  /** POST …/delete — efface ces lignes et rend le nombre de tentatives ; 400 si l'une d'elles n'existe plus. Qui : administrateurs. */
  deleteSignInFailures(ids: number[]): Observable<{ deleted: number }> {
    return this.http.post<{ deleted: number }>(`${this.baseUrl}/admin/sign-in-failures/delete`, { ids });
  }

  /** POST …/export — classeur Excel de ces lignes, dans cet ordre. Qui : administrateurs. */
  exportSignInFailures(ids: number[]): Observable<HttpResponse<Blob>> {
    return this.http.post(`${this.baseUrl}/admin/sign-in-failures/export`, { ids }, { observe: 'response', responseType: 'blob' });
  }

  // ===== Documents SharePoint de l'association =====

  /**
   * GET /api/sharepoint/resolve?url= — adresse d'ouverture d'un document à partir d'un lien SharePoint (lien de partage
   * d'un compte rendu) ; webUrl null si le lien n'est pas résolu (le lien d'origine est alors utilisé).
   */
  resolveSharePointLink(url: string): Observable<{ webUrl: string | null }> {
    return this.http.get<{ webUrl: string | null }>(`${this.baseUrl}/sharepoint/resolve`, { params: { url } });
  }

  /** GET /api/sharepoint/config — bibliothèque configurée ou non (sinon simple lien SharePoint). Qui : membres. */
  getSharePointConfig(): Observable<SharePointConfig> {
    return this.http.get<SharePointConfig>(`${this.baseUrl}/sharepoint/config`);
  }

  /** GET /api/sharepoint/items?path= — contenu d'un dossier ('' : racine de la bibliothèque). Qui : membres. */
  listSharePoint(path: string): Observable<SharePointFolder> {
    return this.http.get<SharePointFolder>(`${this.baseUrl}/sharepoint/items`, { params: { path } });
  }

  /** GET /api/sharepoint/search?q= — recherche de fichiers dans toute la bibliothèque. Qui : membres. */
  searchSharePoint(q: string): Observable<{ query: string; items: SharePointItem[] }> {
    return this.http.get<{ query: string; items: SharePointItem[] }>(`${this.baseUrl}/sharepoint/search`, { params: { q } });
  }

  /** POST /api/sharepoint/upload?path= (multipart) — dépose un fichier dans le dossier. Qui : membres. */
  uploadSharePoint(path: string, file: File): Observable<SharePointItem> {
    const form = new FormData();
    form.append('file', file, file.name);
    return this.http.post<SharePointItem>(`${this.baseUrl}/sharepoint/upload`, form, { params: { path } });
  }

  /** POST /api/sharepoint/folders?path= — crée un sous-dossier. Qui : membres. */
  createSharePointFolder(path: string, name: string): Observable<SharePointItem> {
    return this.http.post<SharePointItem>(`${this.baseUrl}/sharepoint/folders`, { name }, { params: { path } });
  }

  /** Un dossier déjà présent (409) n'empêche pas l'envoi ; toute autre erreur arrête l'opération. */
  uploadToRootFolder(folder: string, file: File): Observable<SharePointItem> {
    return this.createSharePointFolder('', folder).pipe(
      catchError((e: HttpErrorResponse) => e.status === 409 ? of(null) : throwError(() => e)),
      switchMap(() => this.uploadSharePoint(folder, file))
    );
  }

  // ===== Adhérents (onglet Adhérents ; lecture par tous, modifications par le bureau) =====

  /** GET /api/adherents?seasonId= — adhérents de la saison (saison en cours si absente) */
  getAdherents(seasonId?: number): Observable<Adherent[]> {
    const params: Record<string, string> = seasonId ? { seasonId: String(seasonId) } : {};
    return this.http.get<Adherent[]>(`${this.baseUrl}/adherents`, { params });
  }

  /** POST /api/adherents — bureau */
  createAdherent(a: Adherent): Observable<Adherent> {
    return this.http.post<Adherent>(`${this.baseUrl}/adherents`, a);
  }

  /** PUT /api/adherents/{id} — bureau */
  updateAdherent(id: number, a: Adherent): Observable<Adherent> {
    return this.http.put<Adherent>(`${this.baseUrl}/adherents/${id}`, a);
  }

  /** PUT /api/adherents/{id}/fee — bureau : cotisation payée (date du jour) ou non */
  setAdherentFee(id: number, paid: boolean): Observable<Adherent> {
    return this.http.put<Adherent>(`${this.baseUrl}/adherents/${id}/fee`, { paid });
  }

  /**
   * POST /api/adherents/import — bureau : ajoute les adhérents du fichier, ou met à jour ceux déjà présents (même nom
   * et prénom). Réponse : nombre d'adhérents ajoutés et mis à jour.
   */
  importAdherents(seasonId: number | undefined, adherents: Adherent[]): Observable<{ created: number; updated: number }> {
    return this.http.post<{ created: number; updated: number }>(`${this.baseUrl}/adherents/import`, { seasonId, adherents });
  }

  /**
   * GET /api/accounting-editors?seasonId= — comptes, désignés en tête, avec le membre relié et, s'il est au bureau de la
   * saison, son identifiant (`memberId`) ; administrateurs.
   */
  accountingEditors(seasonId?: number | null): Observable<AccountingEditor[]> {
    return this.http.get<AccountingEditor[]>(`${this.baseUrl}/accounting-editors`, { params: seasonId ? { seasonId } : {} });
  }

  /** PUT /api/accounting-editors — autorise ou non un compte à modifier la comptabilité ; administrateurs. */
  setAccountingEditor(username: string, editor: boolean, seasonId?: number | null): Observable<AccountingEditor[]> {
    return this.http.put<AccountingEditor[]>(`${this.baseUrl}/accounting-editors`, { username, editor },
      { params: seasonId ? { seasonId } : {} });
  }

  /** DELETE /api/adherents/{id} — bureau */
  deleteAdherent(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/adherents/${id}`);
  }

  // ===== Galerie photos (Échanges › Photos) =====

  /** GET /api/photos/config — galerie disponible (SharePoint configuré), taille maximale, emojis. Qui : membres. */
  getPhotoConfig(): Observable<PhotoConfig> {
    return this.http.get<PhotoConfig>(`${this.baseUrl}/photos/config`);
  }

  /**
   * GET /api/photos — fil (plus récentes d'abord), filtré, par tranches. `after` : dernière photo reçue, la tranche
   * suivante commence juste après elle (`before`, `beforeId`) ; `offset` n'est lu que par un serveur de la version
   * précédente, qui ne connaît pas ce curseur. Qui : membres.
   */
  getPhotos(filters: PhotoFilters, after: Photo | null, offset: number, limit: number): Observable<PhotoPage> {
    const params: { [name: string]: string } = { ...this.photoFilterParams(filters), offset: String(offset), limit: String(limit) };
    if (after) {
      params['before'] = after.takenAt;
      params['beforeId'] = String(after.id);
    }
    if (filters.until) { params['until'] = filters.until; }
    return this.http.get<PhotoPage>(`${this.baseUrl}/photos`, { params });
  }

  /** GET /api/photos/months — mois qui ont des photos (mêmes filtres que le fil), pour la frise des dates. Qui : membres. */
  getPhotoMonths(filters: PhotoFilters): Observable<PhotoMonth[]> {
    return this.http.get<PhotoMonth[]>(`${this.baseUrl}/photos/months`, { params: this.photoFilterParams(filters) });
  }

  /** GET /api/photos/memories — photos prises ces jours-ci les années précédentes. Qui : membres. */
  getPhotoMemories(): Observable<PhotoMemory[]> {
    return this.http.get<PhotoMemory[]>(`${this.baseUrl}/photos/memories`);
  }

  /** PUT /api/photos/{id}/favorite — ajoute la photo à ses favoris (personnels) ou l'en retire. Qui : membres. */
  setPhotoFavorite(id: number, favorite: boolean): Observable<Photo> {
    return this.http.put<Photo>(`${this.baseUrl}/photos/${id}/favorite`, { favorite });
  }

  private photoFilterParams(filters: PhotoFilters): { [name: string]: string } {
    const params: { [name: string]: string } = {};
    if (filters.season != null) { params['season'] = String(filters.season); }
    if (filters.album) { params['album'] = filters.album; }
    if (filters.uploader) { params['uploader'] = filters.uploader; }
    if (filters.kind) { params['kind'] = filters.kind; }
    if (filters.favorite) { params['favorite'] = 'true'; }
    if (filters.q.trim()) { params['q'] = filters.q.trim(); }
    return params;
  }

  /** GET /api/photos/facets — albums et déposants présents, pour les filtres. Qui : membres. */
  getPhotoFacets(): Observable<PhotoFacets> {
    return this.http.get<PhotoFacets>(`${this.baseUrl}/photos/facets`);
  }

  /** GET /api/photos/targets — saisons et activités proposées au dépôt. Qui : membres. */
  getPhotoTargets(): Observable<PhotoTarget[]> {
    return this.http.get<PhotoTarget[]>(`${this.baseUrl}/photos/targets`);
  }

  /** GET /api/photos/{id} — fiche d'une photo, avec ses commentaires et réactions. Qui : membres. */
  getPhoto(id: number): Observable<PhotoDetail> {
    return this.http.get<PhotoDetail>(`${this.baseUrl}/photos/${id}`);
  }

  /** PUT /api/photos/{id} — légende, saison, activité, date (le fichier change de dossier). Qui : déposant ou bureau. */
  updatePhoto(id: number, info: { caption: string; seasonYear: number; eventId: number | null; takenAt: string; keepAlbum?: boolean }): Observable<Photo> {
    return this.http.put<Photo>(`${this.baseUrl}/photos/${id}`, info);
  }

  /** POST /api/photos/{id}/comments — ajoute un commentaire (1 000 caractères). Qui : membres. */
  addPhotoComment(id: number, body: string): Observable<PhotoDetail> {
    return this.http.post<PhotoDetail>(`${this.baseUrl}/photos/${id}/comments`, { body });
  }

  /** DELETE /api/photos/comments/{id} — supprime un commentaire. Qui : son auteur ou le bureau. */
  deletePhotoComment(commentId: number): Observable<PhotoDetail> {
    return this.http.delete<PhotoDetail>(`${this.baseUrl}/photos/comments/${commentId}`);
  }

  /** PUT /api/photos/{id}/reaction — pose, remplace ou retire (même emoji) sa réaction. Qui : membres. */
  reactToPhoto(id: number, emoji: string): Observable<PhotoDetail> {
    return this.http.put<PhotoDetail>(`${this.baseUrl}/photos/${id}/reaction`, { emoji });
  }

  /** POST /api/photos (multipart) — dépose une photo dans SharePoint et l'ajoute à la galerie. Qui : membres. */
  uploadPhoto(file: Blob, name: string, target: { seasonYear: number; eventId: number | null; caption: string; kind?: string },
              meta: { takenAt: string | null; width: number | null; height: number | null }): Observable<PhotoUploadResult> {
    const form = new FormData();
    form.append('file', file, name);
    form.append('seasonYear', String(target.seasonYear));
    if (target.eventId != null) { form.append('eventId', String(target.eventId)); }
    if (target.caption.trim()) { form.append('caption', target.caption.trim()); }
    if (target.kind) { form.append('kind', target.kind); }
    if (meta.takenAt) { form.append('takenAt', meta.takenAt); }
    if (meta.width && meta.height) {
      form.append('width', String(meta.width));
      form.append('height', String(meta.height));
    }
    return this.http.post<PhotoUploadResult>(`${this.baseUrl}/photos`, form);
  }

  /** PUT /api/photos/{id}/content (multipart) — remplace la photo par sa version retouchée. Qui : déposant ou bureau. */
  replacePhotoContent(id: number, blob: Blob, name: string, width: number, height: number): Observable<Photo> {
    const form = new FormData();
    form.append('file', blob, name);
    form.append('width', String(width));
    form.append('height', String(height));
    return this.http.put<Photo>(`${this.baseUrl}/photos/${id}/content`, form);
  }

  /** GET /api/photos/rescan — écarts entre SharePoint et la galerie (rien n'est modifié). Qui : administrateurs. */
  getPhotoRescan(): Observable<{ toAdd: number; toRemove: number; toUpdate: number }> {
    return this.http.get<{ toAdd: number; toRemove: number; toUpdate: number }>(`${this.baseUrl}/photos/rescan`);
  }

  /**
   * POST /api/photos/rescan — ajoute les images et vidéos déposées dans SharePoint, retire les photos sans fichier,
   * reclasse d'après leurs dossiers celles déjà relues. Qui : administrateurs.
   */
  rescanPhotos(): Observable<{ added: number; removed: number; updated: number }> {
    return this.http.post<{ added: number; removed: number; updated: number }>(`${this.baseUrl}/photos/rescan`, {});
  }

  /** DELETE /api/photos/{id} — supprime la photo (corbeille de SharePoint). Qui : déposant ou bureau. */
  deletePhoto(id: number): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/photos/${id}`);
  }

  // ===== Favoris personnels (étoile) =====

  /** GET /api/me/favorites — mes favoris : clés (étoiles) et lignes du bloc de l'Accueil. Qui : membres, chacun les siens. */
  getFavorites(): Observable<Favorites> {
    return this.http.get<Favorites>(`${this.baseUrl}/me/favorites`);
  }

  /** PUT ou DELETE /api/me/favorites/{type}/{id} — pose ou retire mon étoile ; rend mes favoris à jour. Qui : membres. */
  setFavorite(kind: FavoriteKind, id: number, favorite: boolean): Observable<Favorites> {
    const url = `${this.baseUrl}/me/favorites/${kind}/${id}`;
    return favorite ? this.http.put<Favorites>(url, null) : this.http.delete<Favorites>(url);
  }

  // ===== Comptabilité (Espace bureau) =====

  /**
   * /api/accounting… — comptabilité du bureau (comptes, natures, exercices, écritures, remises de chèques,
   * comptabilités à part) : toute route, lecture comprise, rend l'écran entier de ce que `at` désigne — la comptabilité
   * (`bookId` ; absent : la principale) et son exercice (`exerciseId` ; absent : celui qui est en cours).
   * Qui : administrateurs, et bureau une fois qu'ils la lui ont ouverte ; rouvrir un exercice : administrateurs.
   */
  accounting(method: 'GET' | 'POST' | 'PUT' | 'DELETE', path: string, at?: AccountingAt, body?: unknown): Observable<AccountingOverview> {
    return this.http.request<AccountingOverview>(method, `${this.baseUrl}/accounting${path}`, { body, params: accountingParams(at) });
  }

  /** Taux daté de la prévision Gym ; la date d'effet est inclusive. */
  setAccountingGymRate(at: AccountingAt, activityId: number, effectiveFrom: string, sessionRate: number): Observable<AccountingOverview> {
    return this.accounting('PUT', '/gym-forecast', at, { activityId, effectiveFrom, sessionRate });
  }

  /** Retire un taux daté, sans toucher aux taux antérieurs. */
  removeAccountingGymRate(at: AccountingAt, activityId: number, effectiveFrom: string): Observable<AccountingOverview> {
    const query = new URLSearchParams({ activityId: String(activityId), effectiveFrom }).toString();
    return this.accounting('DELETE', `/gym-forecast?${query}`, at);
  }

  /**
   * GET /api/accounting/books/{id}/merge — ce que ferait la réunion de cette comptabilité à part avec la principale,
   * et ce qui l'empêche ; rien n'est modifié. La réunion elle-même : POST de la même adresse, par `accounting(…)`.
   * Qui : bureau.
   */
  accountingMergePlan(bookId: number): Observable<AccountingMergePlan> {
    return this.http.get<AccountingMergePlan>(`${this.baseUrl}/accounting/books/${bookId}/merge`);
  }

  /** POST /api/accounting/entries/{id}/attachments (multipart) — justificatif d'une écriture : photo, PDF ou document. Qui : bureau. */
  addAccountingAttachment(entryId: number, file: Blob, name: string, at?: AccountingAt): Observable<AccountingOverview> {
    const form = new FormData();
    form.append('file', file, name);
    return this.http.post<AccountingOverview>(`${this.baseUrl}/accounting/entries/${entryId}/attachments`, form,
      { params: accountingParams(at) });
  }

  /**
   * GET /api/accounting/attachments/{id}/content — octets d'un justificatif. Le serveur ne le sert qu'en
   * téléchargement : c'est l'écran qui affiche l'image, ou enregistre le PDF ou le document. Qui : bureau.
   */
  getAccountingAttachment(id: number): Observable<Blob> {
    return this.http.get(`${this.baseUrl}/accounting/attachments/${id}/content`, { responseType: 'blob' });
  }

  /**
   * POST /api/accounting/export — classeur Excel de l'exercice (Bilan, Journal) ; `all` : le classeur complet, toutes les
   * comptabilités et tous leurs exercices. Par POST : un lien ne télécharge rien. Qui : bureau.
   */
  exportAccounting(at?: AccountingAt, all = false): Observable<HttpResponse<Blob>> {
    return this.http.post(`${this.baseUrl}/accounting/export`, null,
      { params: all ? { all: true } : accountingParams(at), observe: 'response', responseType: 'blob' });
  }
}

/** Paramètres d'une demande de la comptabilité : seuls ceux qui sont donnés partent (absents : principale, exercice en cours). */
function accountingParams(at?: AccountingAt): Record<string, number> {
  const params: Record<string, number> = {};
  if (at?.bookId) {
    params['bookId'] = at.bookId;
  }
  if (at?.exerciseId) {
    params['exerciseId'] = at.exerciseId;
  }
  return params;
}
