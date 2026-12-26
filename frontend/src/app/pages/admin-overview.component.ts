import { PluralPipe } from '../components/plural.pipe';
import { Component, OnInit, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { PlanningApiService } from '../services/planning-api.service';
import { ACCOUNTING_TAB, AppStateService } from '../services/app-state.service';
import { NavService } from '../services/nav.service';
import { ChangeHistoryService } from '../services/change-history.service';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { AccountLink } from '../models/planning.models';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { screenRefresh } from '../utils/screen-refresh';

/**
 * Administration › Vue d'ensemble : comptes et dernière connexion de chacun (GET /api/member-links), avec le filtre
 * « Jamais connecté », modifications récentes et état des réglages.
 */
@Component({
  selector: 'section[app-admin-overview]',
  standalone: true,
  imports: [PluralPipe, CommonModule, IconComponent, PersonComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div class="kpis">
      <button type="button" class="card kpi" (click)="nav.go('admin', 'accounts')">
        <span class="lbl"><app-icon class="sm" name="users"></app-icon>Comptes</span><span class="val">{{ accounts.length }}</span>
        <span class="sub">{{ linked | plural:'relié' }} à un membre</span></button>
      <button type="button" class="card kpi" (click)="nav.go('admin', 'accounts')">
        <span class="lbl"><app-icon class="sm" name="check"></app-icon>Connectés cette semaine</span><span class="val">{{ week }}</span>
        <span class="sub">sur {{ accounts.length | plural:'compte' }}</span></button>
      <button type="button" class="card kpi" [class.alert]="inactive.length > 0" (click)="nav.go('admin', 'accounts')">
        <span class="lbl"><app-icon class="sm" name="alert"></app-icon>Sans connexion &gt; 1&nbsp;mois</span><span class="val">{{ inactive.length }}</span>
        <span class="sub">dont {{ never }} sans aucune connexion</span></button>
      <button type="button" class="card kpi" (click)="nav.go('admin', 'history')">
        <span class="lbl"><app-icon class="sm" name="history"></app-icon>Modifications</span><span class="val">{{ recentChanges }}</span>
        <span class="sub">ces 7 derniers jours</span></button>
    </div>
    <div class="home-grid">
      <section class="card"><div class="card-head"><h3>Dernière connexion des membres</h3>
        <button type="button" class="link" (click)="nav.go('admin', 'accounts')">{{ nav.pathLabel('admin', 'accounts') }} <app-icon class="sm" name="arrow"></app-icon></button></div>
        <div class="last-seen-filters">
          <button type="button" class="chip" [class.on]="onlyNever" [attr.aria-pressed]="onlyNever" (click)="toggleNever()"
                  title="N'afficher que les comptes qui n'ont jamais ouvert l'application">Jamais connecté <span class="n">{{ never }}</span></button>
          <span class="muted">{{ shown.length | plural:'compte' }}</span>
        </div>
        <div class="card-body last-seen-list">
          <div class="skeleton" style="height: 48px" *ngIf="loading"></div>
          <p class="muted" *ngIf="!loading && shown.length === 0">{{ onlyNever ? 'Tous les comptes ont déjà ouvert l\'application.' : 'Aucun compte.' }}</p>
          <div class="team" *ngFor="let a of shown; trackBy: trackByUsername"><app-person [name]="a.displayName" [account]="a.key" [compact]="true"></app-person>
            <div class="tx"><b>{{ a.displayName }}</b>
              <small *ngIf="a.lastSeen; else neverTpl" [class.stale]="isStale(a)">Dernière connexion le {{ a.lastSeen | date:'d MMMM yyyy' }} à {{ a.lastSeen | date:'HH:mm' }}</small>
              <ng-template #neverTpl><small class="never">Aucune connexion</small></ng-template></div></div>
        </div></section>
      <div class="stack">
        <section class="card"><div class="card-head"><h3>État</h3></div>
          <div class="set-row"><div class="txt"><b>Lecture seule</b><small>{{ state.readOnlyMode ? 'Activée : seuls les administrateurs peuvent modifier' : 'Désactivée' }}</small></div>
            <div class="ctl"><button type="button" class="btn" (click)="nav.go('admin', 'access')">Modifier</button></div></div>
          <div class="set-row"><div class="txt"><b>Messagerie instantanée</b><small>{{ !state.chatEnabled ? 'Désactivée' : state.chatPrivateEnabled ? 'Activée pour tous les membres' : 'Activée · fil commun «&nbsp;Association&nbsp;» seulement' }}</small></div>
            <div class="ctl"><button type="button" class="btn" (click)="nav.go('admin', 'access')">Modifier</button></div></div>
          <div class="set-row"><div class="txt"><b>Comptabilité</b><small>{{ accountingState }}</small></div>
            <div class="ctl"><button type="button" class="btn" (click)="nav.go('admin', 'access')">Modifier</button></div></div>
          <div class="set-row"><div class="txt"><b>E-mails récapitulatifs</b><small>{{ state.mailEnabled ? 'Activés · chaque jour à 7\u00a0h selon la fréquence de chacun' : 'Désactivés' }}</small></div>
            <div class="ctl"><button type="button" class="btn" (click)="nav.go('admin', 'mail')">Modifier</button></div></div>
          <div class="set-row"><div class="txt"><b>Rapport hebdomadaire</b><small>{{ state.adminReportEnabled ? 'Activé · chaque lundi à 7\u00a0h\u00a030' : 'Désactivé' }}</small></div>
            <div class="ctl"><button type="button" class="btn" (click)="nav.go('admin', 'mail')">Modifier</button></div></div>
          <div class="set-row"><div class="txt"><b>Connexions échouées</b><small>Journal gardé {{ state.signInRetentionMonths }}&nbsp;mois · alerte par e-mail {{ state.signInAlertEnabled ? 'activée' : 'désactivée' }}</small></div>
            <div class="ctl"><button type="button" class="btn" (click)="nav.go('admin', 'security')"><app-icon class="sm" name="lock"></app-icon>Ouvrir</button></div></div>
          <div class="set-row"><div class="txt"><b>Sauvegarde</b><small>Export et import de toutes les données</small></div>
            <div class="ctl"><button type="button" class="btn" (click)="nav.go('admin', 'backup')"><app-icon class="sm" name="download"></app-icon>Ouvrir</button></div></div>
        </section>
      </div>
    </div>`
})
export class AdminOverviewComponent implements OnInit {
  protected readonly state = inject(AppStateService);
  protected readonly nav = inject(NavService);
  private readonly api = inject(PlanningApiService);
  private readonly history = inject(ChangeHistoryService);

  accounts: AccountLink[] = [];
  inactive: AccountLink[] = [];
  /** Comptes affichés : tous, du plus récemment connecté au plus ancien (jamais connectés à la fin), ou seulement ces derniers */
  shown: AccountLink[] = [];
  /** Filtre « Jamais connecté » */
  onlyNever = false;
  linked = 0;
  week = 0;
  never = 0;
  loading = true;

  constructor() {
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : comptes et chiffres relus
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => this.load());
  }

  ngOnInit(): void {
    this.load();
  }

  private load(): void {
    this.api.getMemberLinks().subscribe({
      next: (links) => {
        const now = Date.now();
        const age = (a: AccountLink) => (a.lastSeen ? (now - Date.parse(a.lastSeen)) / 86_400_000 : Infinity);
        this.accounts = links.accounts;
        // Relié : lien confirmé qui désigne un membre de la saison en cours (ni ancien choix non confirmé, ni lien à relier)
        this.linked = links.accounts.filter((a) => a.status === 'admin' && !a.needsRelink && !!a.memberName).length;
        this.week = links.accounts.filter((a) => age(a) <= 7).length;
        this.inactive = links.accounts.filter((a) => age(a) > 31);
        this.never = links.accounts.filter((a) => !a.lastSeen).length;
        this.loading = false;
        this.applyFilter();
      },
      error: () => (this.loading = false)
    });
    // Relu à chaque arrivée : le chiffre « Modifications » suit ce qui vient d'être fait
    this.history.loadChanges();
  }

  toggleNever(): void {
    this.onlyNever = !this.onlyNever;
    this.applyFilter();
  }

  private applyFilter(): void {
    this.shown = this.accounts.filter((a) => !this.onlyNever || !a.lastSeen)
      .sort((a, b) => (b.lastSeen ?? '').localeCompare(a.lastSeen ?? '') || a.displayName.localeCompare(b.displayName, 'fr'));
  }

  /**
   * Comptabilité : ouverte au bureau (et l'appareil où son onglet reste masqué), ou réservée aux administrateurs —
   * elle l'est tant que son onglet est masqué sur ordinateur et sur smartphone (« Menus et onglets »).
   */
  get accountingState(): string {
    if (!this.state.accountingEnabled) {
      return 'Réservée aux administrateurs';
    }
    const masked = this.state.hiddenNavs.mobile.includes(ACCOUNTING_TAB) ? 'smartphone'
      : this.state.hiddenNavs.desktop.includes(ACCOUNTING_TAB) ? 'ordinateur' : '';
    return masked ? `Ouverte au bureau · masquée sur ${masked}` : 'Ouverte au bureau';
  }

  /** Dernière connexion il y a plus d'un mois. */
  isStale(a: AccountLink): boolean {
    return !!a.lastSeen && Date.now() - Date.parse(a.lastSeen) > 31 * 86_400_000;
  }

  trackByUsername(_: number, a: AccountLink): string {
    return a.username;
  }

  get recentChanges(): number {
    const since = new Date(Date.now() - 7 * 86_400_000).toISOString();
    return this.history.changes.filter((c) => c.createdAt >= since).length;
  }
}
