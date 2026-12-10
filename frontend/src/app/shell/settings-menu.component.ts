import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Component, DestroyRef, DoCheck, EventEmitter, Input, OnInit, Output, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from '../services/planning-api.service';
import { AppStateService, TabId } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { GymService } from '../services/gym.service';
import { AndroidNotificationsService } from '../services/android-notifications.service';
import { MessagesService } from '../services/messages.service';
import { IconComponent } from '../components/icon.component';
import { NavService } from '../services/nav.service';
import { NavEditorComponent } from './nav-editor.component';
import { AppSettings, AssociationEvent, Season, SharePointBackupStatus } from '../models/planning.models';
import { androidNotificationBridge } from '../utils/android';
import { downloadBlob } from '../utils/csv';
import { localPrefs } from '../utils/storage';
import { OrganizationIdentityComponent } from './organization-identity.component';
import { MembersAdminComponent } from './members-admin.component';
import { AccountingExportComponent } from './accounting-export.component';
import { NBSP } from '../utils/typography';
import { KeepUnitsPipe } from '../components/keep-units.pipe';
import { screenRefresh } from '../utils/screen-refresh';
import { formatDateFr } from '../utils/dates';

interface PresenceEventSelection {
  id: number;
  seasonId: number;
  draft?: { warn: number; alert: number };
}

/**
 * Cartes de réglages intégrées aux pages Administration et Paramètres.
 */
@Component({
  selector: '[app-settings-menu]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, OrganizationIdentityComponent, NavEditorComponent, MembersAdminComponent,
    AccountingExportComponent, KeepUnitsPipe],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './settings-menu.component.html'
})
export class SettingsMenuComponent implements OnInit, DoCheck {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly nav = inject(NavService);
  protected readonly gym = inject(GymService);
  protected readonly push = inject(AndroidNotificationsService);
  protected readonly messages = inject(MessagesService);
  private readonly api = inject(PlanningApiService);
  private readonly destroyRef = inject(DestroyRef);
  /** L'écran a été quitté (composant détruit) : plus rien ne doit en surgir sur un autre écran */
  private destroyed = false;

  /** Application Android : réglages des notifications lus à l'ouverture des paramètres. */
  ngOnInit(): void {
    this.push.loadPreferences();
  }

  /** Cartes affichées (pages Administration et Paramètres) : appearance, notifications, push, identity, accounts, security, order, mail, season, seasons, thresholds, backup */
  @Input() embed: string[] = [];

  /** Bouton « Relier les comptes aux membres… » */
  @Output() readonly memberLinksOpen = new EventEmitter<void>();

  /** Administration (Accès et affichage, E-mails, Sauvegarde) : active ou désactive une option pour tous (PUT /api/settings). */
  setFlag(flag: 'readOnlyMode' | 'mailEnabled' | 'adminReportEnabled' | 'chatEnabled' | 'chatPrivateEnabled' | 'myTasksStartup'
    | 'backupSharepointEnabled' | 'festivalEnabled', value: boolean): void {
    this.state.saveSettings({ [flag]: value }).subscribe({
      next: (settings) => {
        this.state.applySettings(settings);
        this.state.showToast(flag === 'readOnlyMode'
          ? (value ? 'Mode lecture seule activé pour tous (sauf administrateurs)' : 'Mode lecture seule désactivé')
          : flag === 'chatEnabled'
            ? (value ? 'Messagerie activée' : 'Messagerie désactivée pour tous')
          : flag === 'myTasksStartup'
            ? (value ? 'Fenêtre « Mes tâches à venir » affichée à l\'ouverture' : 'Fenêtre « Mes tâches à venir » désactivée à l\'ouverture')
          : flag === 'chatPrivateEnabled'
            ? (value ? 'Conversations entre membres activées' : 'Messagerie réduite au fil commun « Association »')
          : flag === 'adminReportEnabled'
            ? (value ? 'Rapport hebdomadaire activé' : 'Rapport hebdomadaire désactivé')
          : flag === 'backupSharepointEnabled'
            ? (value ? 'Sauvegarde quotidienne dans SharePoint activée' : 'Sauvegarde quotidienne dans SharePoint désactivée')
          : flag === 'festivalEnabled'
            ? (value ? 'Espace fête ouvert aux membres' : 'Espace fête fermé')
            : (value ? 'Envoi des e-mails activé' : 'Envoi des e-mails désactivé'));
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** Envoie tout de suite le rapport hebdomadaire aux administrateurs (POST /api/admin/report/run). */
  sendAdminReport(): void {
    this.api.sendAdminReport().subscribe({
      next: (r) => this.state.showToast(`Rapport envoyé à ${r.sentTo.join(', ')}`),
      error: (e: HttpErrorResponse) => this.state.showToast(e.error?.message ?? "Échec de l'envoi du rapport")
    });
  }

  /** Envoie tout de suite les e-mails récapitulatifs à tous (POST /api/admin/mail/run). */
  runMailNow(): void {
    this.api.runMailNow().subscribe({
      next: (r) => this.state.showToast(`E-mails envoyés : ${r.sent} (sans envoi : ${r.skipped}, erreurs : ${r.errors})`),
      error: (e: HttpErrorResponse) => this.state.showToast(e.error?.message ?? "Échec de l'envoi des e-mails")
    });
  }

  /** Revient à l'apparence par défaut (choix personnel oublié). */
  resetPersonalAppearance(): void {
    this.appearance.forgetPersonalAppearance();
    this.appearance.applyAppearance();
    this.state.showToast('Apparence par défaut rétablie');
  }

  /** Administrateurs : l'apparence affichée devient celle de tous. */
  saveAppearanceAsDefault(): void {
    const a = this.appearance;
    this.state.saveSettings({ uiDensity: a.uiDensity,
      uiCloseMode: a.closeMode, uiFontScale: a.fontScale, uiDetailNav: a.detailNav, uiDetailSwipe: a.detailSwipe }).subscribe({
      next: (settings) => {
        if (a.subNav === 'menu') {
          // « Menu (☰) » n'a pas de réglage commun : ce choix reste personnel, seul le reste est oublié (un seul envoi).
          a.setPersonalAppearance({ density: undefined, closeMode: undefined, fontScale: undefined, detailNav: undefined, detailSwipe: undefined });
        } else {
          a.forgetPersonalAppearance();
        }
        this.state.applySettings(settings);
        this.state.showToast('Apparence définie par défaut pour tous');
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** Administrateurs : autorise ou non chacun à choisir son apparence (PUT /api/settings). */
  setUserChoice(allowed: boolean): void {
    this.state.saveSettings({ uiUserChoice: allowed }).subscribe({
      next: (settings) => {
        this.state.applySettings(settings);
        this.state.showToast(allowed ? 'Chacun peut maintenant choisir son apparence' : 'Apparence choisie par les administrateurs uniquement');
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  // ===== Administration › Saison et seuils : liste, suppression et nouvelle saison =====

  /** Nom affiché d'un onglet (les administrateurs peuvent le renommer), pour les textes de confirmation. */
  private tab(id: TabId): string | undefined {
    return this.nav.labelOfTab(id);
  }

  /**
   * Supprime une saison après saisie de son nom. Tout ce qui lui est rattaché disparaît (activités, tâches, présences,
   * adhérents, Gym, comptes rendus, sondages) ; l'opération figure dans l'Historique et peut être annulée.
   */
  deleteSeason(season: Season): void {
    const plain = season.label.replace(/[–—]/g, '-');
    const typed = window.prompt(
      `Supprimer la saison ${season.label} ?\n\n` +
      `Ses activités, tâches et commentaires, présences, membres, adhérents, données de l'onglet « ${this.tab('gym')} », comptes rendus et sondages ` +
      `seront supprimés. ${this.tab('notes')}, ${this.tab('admin')}, ${this.tab('stocks')} et comptes ne sont pas touchés.\n\n` +
      `Pour confirmer, saisissez le nom de la saison : ${plain}`);
    if (typed === null) {
      return;
    }
    if (typed.replace(/[\s–—-]+/g, '-').trim() !== plain) {
      this.state.showToast('Le nom saisi ne correspond pas : la saison n\'a pas été supprimée');
      return;
    }
    this.api.deleteSeason(season.id, typed).subscribe({
      next: () => {
        this.state.showToast(`Saison ${season.label} supprimée`);
        if (this.state.dashboard?.season?.id === season.id || this.state.selectedSeasonId === season.id) {
          this.state.selectedSeasonId = undefined;
          localPrefs.remove(AppStateService.SEASON_STORAGE_KEY);
          this.state.loadDashboard();
        }
        this.state.loadSeasons();
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** POST /api/seasons/next après confirmation, puis affichage de la nouvelle saison. */
  createNextSeason(): void {
    const latest = this.state.seasons.find((s) => s.latest);
    if (!latest || !window.confirm(
      `Préparer la saison ${this.state.nextSeasonLabel} ?\n\n` +
      `Recopiés depuis ${latest.label} : activités et tâches (dates décalées d'un an, même jour de la semaine, statut ` +
      `« À faire », responsables « À définir », sans commentaires), membres (présences vides), adhérents (cotisation ` +
      `non payée), participants de l'onglet « ${this.tab('gym')} » (sans paiement, certificat ni bulletin ; ni séances ni compte).\n\n` +
      `La nouvelle saison démarre sans compte rendu ni sondage. ${this.tab('notes')}, ${this.tab('admin')}, ${this.tab('stocks')}, préférences et ` +
      `${this.tab('history')} ne changent pas.\n\n` +
      `Supprimés : les actions « ${this.tab('todo')} » déjà faites et les messages dont la date de fin est passée.\n\n` +
      `La saison ${latest.label} reste entièrement consultable depuis le choix de la saison.`)) {
      return;
    }
    this.api.createNextSeason().subscribe({
      next: (created) => {
        this.state.showToast(`Saison ${created.label} créée`);
        this.state.loadSeasons();
        this.state.selectSeason(created);
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** Carte affichée : demandée par `embed`, et réservée aux administrateurs pour les réglages communs. */
  showSection(id: string): boolean {
    if (!this.embed.includes(id)) {
      return false;
    }
    const adminOnly = ['identity', 'accounts', 'security', 'order', 'mail', 'season', 'seasons', 'thresholds', 'backup'];
    if (adminOnly.includes(id)) {
      return this.state.isAdmin && (id !== 'season' || !!this.state.nextSeasonLabel);
    }
    return id !== 'push' || !!androidNotificationBridge();
  }

  /** PUT /api/me/notifications (fréquence uniquement ; l'adresse e-mail n'est pas modifiable). */
  saveNotifications(): void {
    this.api.updateNotifications(this.state.notifDraft.frequency).subscribe({
      next: (n) => {
        this.state.notif = n;
        this.state.notifDraft = { frequency: n.frequency, externalEmail: n.externalEmail ?? '' };
        this.state.showToast('Préférences d\'e-mail enregistrées');
      },
      error: (e: HttpErrorResponse) => this.state.showToast(e.error?.message ?? "Erreur lors de l'enregistrement")
    });
  }

  /** POST /api/me/notifications/test : e-mail de test à soi-même. */
  sendTestMail(): void {
    this.api.sendTestMail().subscribe({
      next: (r) => this.state.showToast(`E-mail envoyé à ${r.sentTo}`),
      error: (e: HttpErrorResponse) => this.state.showToast(e.error?.message ?? "Échec de l'envoi de l'e-mail")
    });
  }

  /** Administration › Sauvegarde : import en cours, ou fichier choisi dont le format attend la lecture de l'état */
  importInProgress = false;

  /** Export en cours (bouton désactivé) */
  exportInProgress = false;

  /** « Exporter » : le fichier de sauvegarde est demandé au serveur (POST), puis enregistré par le navigateur. */
  exportBackup(): void {
    if (this.exportInProgress) {
      return;
    }
    this.exportInProgress = true;
    this.api.exportBackup().subscribe({
      next: (response) => {
        this.exportInProgress = false;
        // Réponse sans en-tête Content-Disposition : nom de repli, au nom de sauvegarde de l'installation s'il est connu
        const fallback = this.backupStatus?.backupName ? `${this.backupStatus.backupName}-sauvegarde.json` : 'sauvegarde.json';
        const name = /filename="([^"]+)"/.exec(response.headers.get('Content-Disposition') ?? '')?.[1] ?? fallback;
        if (response.body) {
          downloadBlob(name, response.body);
        }
      },
      error: (e: HttpErrorResponse) => {
        this.exportInProgress = false;
        this.state.onWriteError(e);
      }
    });
  }

  /** Import d'une sauvegarde : remplace toutes les données après confirmation. */
  importBackupFile(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = '';
    if (!file) {
      return;
    }
    const reader = new FileReader();
    reader.onload = () => {
      // Écran quitté pendant la lecture du fichier : le fichier choisi est abandonné
      if (this.destroyed) {
        return;
      }
      let data: { format?: string; exportedAt?: string; exportedBy?: string };
      try {
        data = JSON.parse(String(reader.result));
      } catch {
        this.state.showToast(`Fichier illisible : ce n'est pas une sauvegarde ${this.state.org.appName}`.trimEnd());
        return;
      }
      const format = data?.format;
      const refuse = () => this.state.showToast(`Ce fichier n'est pas une sauvegarde ${this.state.org.appName}`.trimEnd());
      // Sans format, ce n'est la sauvegarde d'aucune installation
      if (typeof format !== 'string') {
        refuse();
        return;
      }
      // Le format des sauvegardes de l'installation est annoncé par le serveur avec l'état de la sauvegarde : le
      // fichier d'une autre installation est refusé par l'écran, sans confirmation ni appel. Fichier choisi avant la
      // réponse de l'état : l'écran l'attend pour juger (pas de second fichier d'ici là). Lecture en échec : seul ce
      // qui n'est visiblement pas une sauvegarde est écarté, et le serveur tranche. Écran quitté pendant cette
      // attente : le fichier choisi est abandonné (ni confirmation, ni refus, ni import ne surgit ailleurs).
      this.importInProgress = true;
      this.whenBackupStatusAnswered(() => {
        this.importInProgress = false;
        const expected = this.backupStatus?.backupFormat;
        if (expected ? format !== expected : !format.endsWith('-backup')) {
          refuse();
          return;
        }
        this.confirmAndImport(data);
      });
    };
    reader.readAsText(file);
  }

  /** Le fichier est une sauvegarde de l'installation : confirmation, puis import. */
  private confirmAndImport(data: { format?: string; exportedAt?: string; exportedBy?: string }): void {
    const when = (data.exportedAt ?? '?').replace('T', ' à ');
    if (!window.confirm(`Remplacer TOUTES les données actuelles par la sauvegarde du ${when}` +
        (data.exportedBy ? ` (${data.exportedBy})` : '') + ` ?\n\n` +
        `Saisons, événements, tâches, ${this.tab('todo')}, membres, adhérents, présences, ${this.tab('admin')}, messages, comptes rendus, ` +
        `${this.tab('notes')}, ${this.tab('stocks')}, ${this.tab('polls')}, ${this.tab('gym')}, comptes (préférences, thèmes) et paramètres seront remplacés.\n` +
        `L'opération est enregistrée dans l'onglet « ${this.tab('history')} » et peut être annulée.`)) {
      return;
    }
    this.importInProgress = true;
    this.api.importBackup(data).subscribe({
      next: (summary) => {
        this.importInProgress = false;
        const tasks = summary.rows['planning_tasks'] ?? 0;
        const entries = summary.rows['admin_accounts'] ?? 0;
        this.state.showToast(`Import terminé : ${tasks} tâches, ${entries} entrées administratives`);
        this.state.importRemindersFailed = false;
        this.reloadAfterImport();
      },
      error: (e: HttpErrorResponse) => {
        this.importInProgress = false;
        // Erreur 500 portant « imported » : l'import est FAIT, seule la reprise propre à l'installation a échoué.
        // Les données sont relues comme après un import réussi, et l'avertissement reste jusqu'à sa fermeture ;
        // le message passager le signale aussi à qui a quitté l'écran de la sauvegarde pendant l'import.
        if (e.error?.imported === true) {
          this.state.importRemindersFailed = true;
          this.state.showToast(`Import fait, mais la reprise propre à l'installation a échoué : voir ${this.nav.pathLabel('admin', 'backup')}`,
            AppStateService.ERROR_TOAST_MS);
          this.reloadAfterImport();
          return;
        }
        this.state.showToast(e.error?.message ?? 'Import impossible');
      }
    });
  }

  /** Les données viennent d'être remplacées par un import : tout ce que l'application garde en mémoire est relu. */
  private reloadAfterImport(): void {
    this.state.selectedSeasonId = undefined;
    localPrefs.remove(AppStateService.SEASON_STORAGE_KEY);
    this.state.loadSeasons();
    this.state.loadDashboard();
    // Paramètres communs et compte (thèmes Ordinateur / Smartphone, préférences) : remplacés eux aussi
    this.state.loadSettings();
    this.state.loadMe();
    this.messages.loadActiveMessages();
    // Les autres écrans relisent leurs données en s'ouvrant ; la Gym garde les siennes en mémoire
    if (this.gym.loaded) this.gym.load();
  }

  /** Ferme l'avertissement « import fait, reprise en échec » ; le foyer du clavier passe à la commande voisine. */
  closeImportWarning(next: HTMLElement): void {
    this.state.importRemindersFailed = false;
    next.focus();
  }

  /** Administration › Sauvegarde : état de la sauvegarde quotidienne dans SharePoint (absent tant qu'il n'est pas lu) */
  backupStatus?: SharePointBackupStatus;
  /** L'état n'a pas pu être lu */
  backupStatusFailed = false;
  /** « Sauvegarder maintenant » en cours (bouton désactivé : pas de second dépôt) */
  sharePointBackupInProgress = false;
  private backupStatusRequested = false;
  /** Une lecture de l'état est partie, sa réponse n'est pas arrivée */
  private backupStatusLoading = false;
  /** Ce qui attend la réponse de la lecture en cours */
  private backupStatusWaiters: (() => void)[] = [];

  /**
   * L'état se lit quand le bloc s'affiche : au démarrage, l'écran est créé avant que le rôle soit connu, et la route est
   * réservée aux administrateurs.
   */
  ngDoCheck(): void {
    if (!this.backupStatusRequested && this.showSection('backup')) {
      this.backupStatusRequested = true;
      this.loadBackupStatus();
    }
  }

  private loadBackupStatus(): void {
    // Écran quitté (une réponse tardive d'un dépôt y ramène) : rien à relire
    if (this.destroyed) {
      return;
    }
    this.backupStatusLoading = true;
    const answered = () => {
      this.backupStatusLoading = false;
      this.backupStatusWaiters.splice(0).forEach((next) => next());
    };
    // Lecture abandonnée avec l'écran : sa réponse ne réveille plus ce qui l'attendait
    this.api.sharePointBackupStatus().pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (status) => {
        this.backupStatus = status;
        this.backupStatusFailed = false;
        answered();
      },
      error: () => {
        this.backupStatusFailed = true;
        answered();
      }
    });
  }

  /**
   * Appelle `next` quand l'état est lu ou sa lecture en échec : tout de suite si c'est déjà le cas, sinon à la réponse
   * de la lecture en cours — lancée ici si aucune ne l'est, jamais en double.
   */
  private whenBackupStatusAnswered(next: () => void): void {
    if (this.backupStatus || this.backupStatusFailed) {
      next();
      return;
    }
    this.backupStatusWaiters.push(next);
    if (!this.backupStatusLoading) {
      this.backupStatusRequested = true;
      this.loadBackupStatus();
    }
  }

  /** La dernière erreur n'est montrée que si aucune sauvegarde n'a réussi depuis. */
  get backupErrorShown(): boolean {
    const s = this.backupStatus;
    return !!s?.lastError && !!s.lastErrorAt && (!s.lastSuccessAt || s.lastErrorAt > s.lastSuccessAt);
  }

  /** « Sauvegarder maintenant » : même dépôt que la tâche de la nuit (POST /api/backup/sharepoint). */
  backupToSharePointNow(): void {
    if (this.sharePointBackupInProgress) {
      return;
    }
    this.sharePointBackupInProgress = true;
    this.api.backupToSharePoint().subscribe({
      next: (status) => {
        this.sharePointBackupInProgress = false;
        this.backupStatus = status;
        this.state.showToast(`Sauvegarde déposée dans SharePoint : ${status.lastFile ?? status.folder}`);
      },
      error: (e: HttpErrorResponse) => {
        this.sharePointBackupInProgress = false;
        this.state.showToast(e.error?.message ?? 'Sauvegarde dans SharePoint impossible');
        // L'erreur vient d'être enregistrée par le serveur : elle s'affiche dans le bloc
        this.loadBackupStatus();
      }
    });
  }

  /** Copie modifiable des seuils (Administration › Saison et seuils) */
  thresholdsDraft = { ...this.state.thresholds };
  /** Seuils dont la copie a été tirée : tant que le formulaire n'a pas été touché, il suit les réglages relus */
  private thresholdsBase = this.state.thresholds;
  private presenceEventSelection?: PresenceEventSelection;

  constructor() {
    this.destroyRef.onDestroy(() => {
      this.destroyed = true;
      this.backupStatusWaiters = [];
    });
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : ce que ces cartes lisent elles-mêmes est relu
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => {
      this.push.loadPreferences();
      if (this.backupStatusRequested && !this.backupStatusLoading && !this.sharePointBackupInProgress) {
        this.loadBackupStatus();
      }
    });
    this.state.settingsApplied.pipe(takeUntilDestroyed()).subscribe(() => {
      const b = this.thresholdsBase;
      const d = this.thresholdsDraft;
      const untouched = b.membersWarnPct === d.membersWarnPct && b.membersAlertPct === d.membersAlertPct
        && b.fdfWarnPct === d.fdfWarnPct && b.fdfAlertPct === d.fdfAlertPct;
      this.thresholdsBase = this.state.thresholds;
      if (untouched) {
        this.thresholdsDraft = { ...this.state.thresholds };
      }
    });
    this.state.dashboardApplied.pipe(takeUntilDestroyed()).subscribe(() => {
      if (!this.presenceEvent) {
        this.presenceEventSelection = undefined;
      }
    });
  }

  /** Seuils modifiés dans le formulaire (bouton « Enregistrer » actif). */
  get thresholdsChanged(): boolean {
    const t = this.state.thresholds;
    const d = this.thresholdsDraft;
    return t.membersWarnPct !== d.membersWarnPct || t.membersAlertPct !== d.membersAlertPct
      || t.fdfWarnPct !== d.fdfWarnPct || t.fdfAlertPct !== d.fdfAlertPct;
  }

  get presenceEvent(): AssociationEvent | undefined {
    const selection = this.presenceEventSelection;
    return selection && selection.seasonId === this.state.season?.id
      ? this.state.dashboard?.events.find((event) => event.id === selection.id)
      : undefined;
  }

  get presenceEventValue(): string {
    return String(this.presenceEvent?.id ?? '');
  }

  presenceEventLabel(event: AssociationEvent): string {
    return `${event.name} — ${event.dateJ ? formatDateFr(event.dateJ) : 'sans date'} (n°${NBSP}${event.id})`;
  }

  selectPresenceEvent(value: string): void {
    if (this.state.dashboardSeasonChanging) return;
    const id = Number(value);
    const season = this.state.season;
    this.presenceEventSelection = season && this.state.dashboard?.events.some((event) => event.id === id)
      ? { id, seasonId: season.id }
      : undefined;
  }

  get eventThresholds() {
    const event = this.presenceEvent;
    if (!event) return undefined;
    const effective = this.state.effectivePresenceThresholds(event);
    const draft = this.presenceEventSelection?.draft;
    return draft ? { ...effective, ...draft } : effective;
  }

  get canEditEventThresholds(): boolean {
    const id = this.presenceEvent?.id;
    return id != null && this.state.canEditEventPresenceThresholds(id);
  }

  get canResetEventThresholds(): boolean {
    return this.canEditEventThresholds && (this.eventThresholds?.source === 'event' || !!this.presenceEventSelection?.draft);
  }

  updateEventThreshold(field: 'warn' | 'alert', value: number): void {
    const selection = this.presenceEventSelection;
    const thresholds = this.eventThresholds;
    if (!selection || !thresholds || !this.canEditEventThresholds) return;
    selection.draft = { warn: thresholds.warn, alert: thresholds.alert, [field]: value };
  }

  saveEventThresholds(reset = false): void {
    const selection = this.presenceEventSelection;
    const thresholds = this.eventThresholds;
    if (!selection || !thresholds || !this.canEditEventThresholds) return;
    if (reset && thresholds.source !== 'event') {
      selection.draft = undefined;
      return;
    }
    const { warn, alert } = thresholds;
    if (!reset && (![warn, alert].every((v) => Number.isInteger(v) && 0 <= v && v <= 100) || alert > warn)) return;
    const username = this.state.me?.username;
    const sameAdmin = () => !this.state.accountLeft && this.state.me?.username === username
      && this.state.isAdmin && !this.state.readOnlyView;
    this.state.saveEventPresenceThresholds(selection.id, {
      presenceWarnPct: reset ? null : warn,
      presenceAlertPct: reset ? null : alert
    })?.subscribe({
      next: () => {
        // Ne pas intervenir dans un formulaire ouvert depuis le départ de cette demande.
        if (this.presenceEventSelection === selection) selection.draft = undefined;
        if (sameAdmin() && !this.destroyed && this.presenceEventSelection === selection && !this.state.dashboardSeasonChanging) {
          this.state.showToast(reset ? 'Seuils par défaut rétablis' : "Seuils de l'événement enregistrés");
        }
      },
      error: (e: HttpErrorResponse) => {
        if (sameAdmin()) this.state.onWriteError(e);
      }
    });
  }

  /** Saisie en cours du dossier des photos ; null : le champ montre le réglage (même arrivé après l'ouverture de l'écran) */
  private photosFolderEdit: string | null = null;

  get photosFolderDraft(): string {
    return this.photosFolderEdit ?? this.state.photosFolder;
  }

  set photosFolderDraft(value: string) {
    this.photosFolderEdit = value;
  }

  /** Administration › Accès et affichage : dossier SharePoint de la galerie photos (vide : dossier par défaut). */
  savePhotosFolder(): void {
    this.state.saveSettings({ photosFolder: this.photosFolderDraft.trim() }).subscribe({
      next: (settings) => {
        this.state.applySettings(settings);
        this.photosFolderEdit = null;
        this.state.showToast(`Dossier des photos : « ${this.state.photosFolder} »`);
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** Administration › Accès et affichage : présentation de la galerie photos, taille de ses miniatures sur smartphone. */
  setPhotoDisplay(choice: Pick<AppSettings, 'photoLayout' | 'photoThumbsMobile'>): void {
    this.state.saveSettings(choice).subscribe({
      next: (settings) => {
        this.state.applySettings(settings);
        this.state.showToast(choice.photoLayout ? 'Présentation de la galerie enregistrée' : 'Taille des miniatures enregistrée');
      },
      error: (e: HttpErrorResponse) => {
        this.state.loadSettings();
        this.state.onWriteError(e);
      }
    });
  }

  /** Administration › Saison et seuils : vérifie les valeurs puis enregistre (PUT /api/settings). */
  saveThresholds(): void {
    const d = this.thresholdsDraft;
    const values = [d.membersWarnPct, d.membersAlertPct, d.fdfWarnPct, d.fdfAlertPct];
    if (values.some((v) => v === null || v === undefined || isNaN(v) || v < 0 || v > 100)) {
      this.state.showToast(`Les seuils doivent être compris entre 0 et 100${NBSP}%`);
      return;
    }
    if (d.membersAlertPct > d.membersWarnPct || d.fdfAlertPct > d.fdfWarnPct) {
      this.state.showToast('Le seuil rouge doit être inférieur ou égal au seuil orange');
      return;
    }
    this.state.saveSettings({ ...d }).subscribe({
      next: (settings) => {
        this.state.applySettings(settings);
        this.thresholdsBase = this.state.thresholds;
        this.thresholdsDraft = { ...this.state.thresholds };
        this.state.showToast('Seuils de présence enregistrés');
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }
}
