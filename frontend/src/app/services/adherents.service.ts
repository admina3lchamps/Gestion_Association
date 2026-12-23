import { plural } from '../utils/typography';
import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { NavService } from './nav.service';
import { Adherent, AdherentRole } from '../models/planning.models';
import { normalizeForSearch } from '../utils/text';
import { downloadText, normalizeHeader, parseAmount, parseCsv, parseDateFr, parseYesNo, toCsv } from '../utils/csv';

/**
 * Onglet Adhérents : adhérents de la saison et cotisations (injecté sous le nom `adherents`).
 *  - liste (GET /api/adherents), recherche et filtre de cotisation ; case « Cotisation payée » (PUT /api/adherents/{id}/fee) ;
 *  - fiche d'un adhérent (AdherentDialogComponent) avec verrou d'édition « adherent » (PUT/DELETE /api/locks/adherent/{id}),
 *    enregistrement (POST/PUT /api/adherents) et suppression (DELETE /api/adherents/{id}) ;
 *  - export et import d'un fichier CSV (POST /api/adherents/import) ;
 *  - lien avec un membre de l'association (`personId`, choisi dans la fiche par le bureau) : la pastille de l'adhérent
 *    montre l'image du compte relié à ce membre par un administrateur ; jamais déduit du nom ni de l'adresse.
 * Modifications réservées au bureau, sur une saison non terminée.
 */
@Injectable({ providedIn: 'root' })
export class AdherentsService {
  constructor(
    private api: PlanningApiService,
    private state: AppStateService,
    private nav: NavService
  ) {
    // Liste déjà chargée (Adhérents, Suivi du bureau) : relue pour la saison choisie
    state.seasonSelected.subscribe((season) => {
      if (state.activeTab === 'adherents' || this.loadedOnce) {
        this.loadAdherents(season.id);
      }
    });
  }

  // ===== Liste et cotisations =====

  list: Adherent[] = [];
  /** La liste a déjà été demandée : elle suit alors la saison choisie */
  private loadedOnce = false;
  private read = 0;
  adherentsLoading = false;
  /** Recherche par nom, prénom, e-mail ou téléphone */
  adherentSearch = '';
  /** Filtre de la cotisation (bureau) */
  adherentFeeFilter: 'all' | 'paid' | 'unpaid' = 'all';
  /** Filtre du statut (adhérent, membre) */
  adherentRoleFilter: 'all' | AdherentRole = 'all';

  /** Arrivée sur l'écran : recherche vide, tous les adhérents. */
  resetFilters(): void {
    this.adherentSearch = '';
    this.adherentRoleFilter = 'all';
    this.adherentFeeFilter = 'all';
  }

  /**
   * Ouvre Espace bureau › Adhérents avec le filtre de cotisation indiqué (recherche et filtre du statut effacés) :
   * liens du suivi du bureau (« cotisations en attente »).
   */
  showList(fee: 'all' | 'paid' | 'unpaid' = 'all'): void {
    this.adherentSearch = '';
    this.adherentRoleFilter = 'all';
    this.adherentFeeFilter = fee;
    this.nav.goFiltered('bureau', 'adherents');
  }

  /**
   * Statuts proposés dans la fiche et le filtre. Le bureau n'est plus un statut d'adhérent : il se compose sur les
   * membres (Administration › Comptes et bureau). Une fiche qui porte encore l'ancien statut « BUREAU » (gardé en
   * base, rappelé sous la liste des membres) s'affiche, se filtre et s'exporte comme « Membre ».
   */
  readonly roles: { value: AdherentRole; label: string }[] = [
    { value: 'ADHERENT', label: 'Adhérent' },
    { value: 'MEMBRE', label: 'Membre' }
  ];
  /** Fiche ouverte (copie modifiable ; sans id : nouvel adhérent) */
  adherentDraft?: Adherent;
  /** Fiche en consultation seule : nom de la personne qui modifie déjà cet adhérent */
  adherentLockedBy = '';
  /** Enregistrement de la fiche en cours : bouton désactivé (pas de double envoi) */
  adherentSaving = false;
  /**
   * Choix « Membre de l'association » de la fiche ouverte (composés à son ouverture : tableau gardé) : les membres de la
   * saison de l'adhérent, et le membre déjà relié s'il n'en fait plus partie.
   */
  personOptions: { personId: number; label: string }[] = [];
  private adherentLockTimer?: ReturnType<typeof setInterval>;
  private adherentLockId?: number;

  /** Bureau, saison modifiable, hors lecture seule et hors « vue comme » */
  get canEditAdherents(): boolean {
    return this.state.canEditSeasonBureau;
  }

  /** GET /api/adherents pour la saison affichée */
  loadAdherents(seasonId = this.state.selectedSeasonId ?? this.state.dashboard?.season?.id): void {
    const read = ++this.read;
    this.adherentsLoading = true;
    this.loadedOnce = true;
    this.api.getAdherents(seasonId).subscribe({
      next: (list) => {
        if (read !== this.read) return;
        this.list = list;
        this.adherentsLoading = false;
      },
      error: (e: HttpErrorResponse) => {
        if (read !== this.read) return;
        this.adherentsLoading = false;
        this.state.onReadError(e);
      }
    });
  }

  /** Une recherche ne doit pas rouvrir la fiche d'avant la purge, même si la relecture échoue. */
  reloadAfterPurge(): void {
    if (!this.loadedOnce) return;
    if (this.adherentDraft && !this.state.season?.editable) this.closeAdherent();
    this.list = [];
    this.loadAdherents();
  }

  /** Adhérents affichés (recherche, statut et cotisation), dans l'ordre alphabétique du serveur */
  get visibleAdherents(): Adherent[] {
    const q = normalizeForSearch(this.adherentSearch.trim());
    return this.list.filter((a) => {
      if (this.adherentFeeFilter === 'paid' && !a.feePaid) return false;
      if (this.adherentFeeFilter === 'unpaid' && a.feePaid) return false;
      if (this.adherentRoleFilter !== 'all' && this.shownRole(a.role) !== this.adherentRoleFilter) return false;
      return !q || normalizeForSearch([a.lastName, a.firstName, a.email, a.phone].filter(Boolean).join(' ')).includes(q);
    });
  }

  /** Statut tel qu'il s'affiche : l'ancien statut « BUREAU » est un « Membre » ; absent : « Adhérent ». */
  shownRole(role?: AdherentRole | null): AdherentRole {
    return role === 'BUREAU' ? 'MEMBRE' : role ?? 'ADHERENT';
  }

  /** Statut affiché sous le nom : « Membre » ; rien pour un simple adhérent (cas le plus fréquent, inutile de le répéter). */
  roleBadge(a: Adherent): string {
    return this.shownRole(a.role) === 'MEMBRE' ? 'Membre' : '';
  }

  /** Libellé d'un statut (« Adhérent », « Membre ») */
  roleLabel(role?: AdherentRole | null): string {
    return this.roles.find((r) => r.value === this.shownRole(role))?.label ?? 'Adhérent';
  }

  /**
   * Statut lu dans un fichier : « membre » ou « adhérent ». Vide ou autre (dont « Bureau » et une fonction du bureau,
   * qui ne sont plus des statuts d'adhérent) : null, le statut enregistré est conservé à l'import.
   */
  static parseRole(text: string): AdherentRole | null {
    const t = normalizeForSearch(text.trim());
    if (!t) return null;
    if (t.startsWith('membre')) return 'MEMBRE';
    if (t.startsWith('adherent')) return 'ADHERENT';
    return null;
  }

  summary(visible: Adherent[]): string {
    const count = visible.length;
    const paid = visible.filter((a) => a.feePaid).length;
    const role = this.adherentRoleFilter === 'MEMBRE' ? 'membre' : 'adhérent';
    const filtered = this.adherentRoleFilter !== 'all' || this.adherentFeeFilter !== 'all' || !!this.adherentSearch.trim();
    const total = filtered ? ` sur ${this.list.length}` : '';
    return `${count}\u00a0${role}${count > 1 ? 's' : ''}${total} · ${paid}\u00a0${paid > 1 ? 'cotisations payées' : 'cotisation payée'}`;
  }

  /** « Prénom Nom » (la liste reste triée par nom) */
  adherentName(a: Adherent): string {
    return [a.firstName, a.lastName].filter(Boolean).join(' ');
  }

  /**
   * Case « Cotisation payée » cochée ou décochée dans la liste : PUT /api/adherents/{id}/fee (date du jour).
   * {@code box} : la case cliquée, remise dans l'état enregistré si l'écriture est refusée.
   */
  toggleAdherentFee(a: Adherent, paid: boolean, box?: HTMLInputElement): void {
    if (!a.id) {
      return;
    }
    this.api.setAdherentFee(a.id, paid).subscribe({
      next: (saved) => (this.list = this.list.map((x) => (x.id === saved.id ? saved : x))),
      error: (e: HttpErrorResponse) => {
        // `a.feePaid` n'a pas changé : Angular ne réécrit donc pas la case, il faut la remettre à la main
        if (box) {
          box.checked = !!a.feePaid;
        }
        this.state.onWriteError(e);
        this.loadAdherents();
      }
    });
  }

  // ===== Fiche d'un adhérent (avec verrou d'édition) =====

  /**
   * Ouvre la fiche d'un adhérent (ou d'un nouvel adhérent). Bureau : pose un verrou d'édition (« adherent »), renouvelé
   * tant que la fiche est ouverte ; s'il est déjà pris, la fiche est en consultation seule.
   */
  openAdherent(a?: Adherent): void {
    this.closeAdherent();
    this.adherentDraft = a ? { ...a } : { lastName: '', firstName: '', email: '', phone: '', feePaid: false, comment: '', role: 'ADHERENT', personId: null };
    this.personOptions = this.personChoices(this.adherentDraft);
    const id = a?.id;
    if (!id || !this.canEditAdherents) {
      return;
    }
    this.api.acquireLock('adherent', id).subscribe({
      next: () => {
        if (this.adherentDraft?.id !== id) {
          this.api.releaseLock('adherent', id).subscribe({ error: () => undefined });
          return;
        }
        this.adherentLockId = id;
        this.adherentLockTimer = setInterval(
          () => this.api.acquireLock('adherent', id).subscribe({ error: () => undefined }), AppStateService.LOCK_RENEW_MS);
      },
      error: (e: HttpErrorResponse) => {
        if (e.status !== 409 || this.adherentDraft?.id !== id) {
          return;
        }
        if (e.error?.lockedBy) {
          this.adherentLockedBy = e.error.lockedBy;
        } else {
          // 409 sans « lockedBy » : saison terminée (message du serveur) ; la relecture passe la fiche en consultation seule
          this.state.onWriteError(e);
        }
      }
    });
  }

  /**
   * Membres de l'association (catégorie Membre) de la saison de l'adhérent, par leur identité de personne ; « (désactivé) »
   * et « relié à … » (autre adhérent de la saison : le serveur refusera ce choix) sont dits dans le libellé. Une personne
   * déjà reliée qui n'est plus membre de cette saison reste proposée, en tête, comme choix courant.
   */
  private personChoices(d: Adherent): { personId: number; label: string }[] {
    const season = d.seasonId ?? this.state.dashboard?.season?.id;
    const rows = this.state.dashboard?.season?.id === season ? this.state.dashboard?.memberMatrix.rows ?? [] : [];
    const linked = new Map<number, string>();
    for (const a of this.list) {
      if (a.personId != null && a.id !== d.id) {
        linked.set(a.personId, this.adherentName(a));
      }
    }
    const options = rows
      .filter((r) => r.category === 'MEMBRE' && r.personId != null)
      .map((r) => {
        const other = linked.get(r.personId!);
        return { personId: r.personId!, label: r.name + (r.inactive ? ' (désactivé)' : '') + (other ? ` — relié à ${other}` : '') };
      })
      .sort((x, y) => x.label.localeCompare(y.label, 'fr'));
    if (d.personId != null && !options.some((o) => o.personId === d.personId)) {
      options.unshift({ personId: d.personId, label: `${d.personName ?? 'Membre'} (pas membre de cette saison)` });
    }
    return options;
  }

  /** Fiche modifiable : bureau, et pas de verrou pris par une autre personne */
  get adherentEditable(): boolean {
    return this.canEditAdherents && !this.adherentLockedBy;
  }

  /** Ferme la fiche et libère le verrou */
  closeAdherent(): void {
    clearInterval(this.adherentLockTimer);
    this.adherentLockTimer = undefined;
    if (this.adherentLockId) {
      this.api.releaseLock('adherent', this.adherentLockId).subscribe({ error: () => undefined });
      this.adherentLockId = undefined;
    }
    this.adherentDraft = undefined;
    this.personOptions = [];
    this.adherentLockedBy = '';
  }

  /** POST ou PUT /api/adherents (nom obligatoire) */
  saveAdherent(): void {
    const d = this.adherentDraft;
    if (this.adherentSaving) {
      return;
    }
    if (!d || !d.lastName?.trim()) {
      this.state.showToast('Le nom est obligatoire');
      return;
    }
    const payload: Adherent = {
      ...d,
      lastName: d.lastName.trim(),
      firstName: d.firstName?.trim() || null,
      email: d.email?.trim() || null,
      phone: d.phone?.trim() || null,
      comment: d.comment?.trim() || null,
      personId: d.personId ?? null,
      seasonId: this.state.dashboard?.season?.id
    };
    const request = d.id ? this.api.updateAdherent(d.id, payload) : this.api.createAdherent(payload);
    this.adherentSaving = true;
    request.subscribe({
      next: () => {
        this.adherentSaving = false;
        this.closeAdherent();
        this.loadAdherents();
        this.state.showToast(d.id ? 'Adhérent enregistré' : 'Adhérent ajouté');
      },
      error: (e: HttpErrorResponse) => {
        this.adherentSaving = false;
        this.state.onWriteError(e);
      }
    });
  }

  /** DELETE /api/adherents/{id} après confirmation */
  deleteAdherent(): void {
    const d = this.adherentDraft;
    if (!d?.id || !window.confirm(`Supprimer l'adhérent « ${this.adherentName(d)} » ?`)) {
      return;
    }
    this.api.deleteAdherent(d.id).subscribe({
      next: () => {
        this.closeAdherent();
        this.loadAdherents();
        this.state.showToast('Adhérent supprimé');
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  // ===== Export et import d'un fichier CSV (tableur) =====

  /** Colonnes du fichier CSV (export et import, dans cet ordre) */
  private static readonly ADHERENT_CSV_HEADER = ['Nom', 'Prénom', 'E-mail', 'Téléphone', 'Cotisation payée',
    'Date de paiement', 'Montant', 'Commentaire', 'Statut'];

  /** Bureau : télécharge les adhérents de la saison (fichier « adherents-2026-2027.csv », ouvrable dans Excel) */
  exportAdherentsCsv(): void {
    const rows = this.list.map((a) => [a.lastName, a.firstName, a.email, a.phone, a.feePaid ? 'oui' : 'non',
      a.feePaidAt ? a.feePaidAt.split('-').reverse().join('/') : '',
      a.feeAmount === null || a.feeAmount === undefined ? '' : String(a.feeAmount).replace('.', ','), a.comment,
      this.roleLabel(a.role)]);
    const season = (this.state.dashboard?.season?.label ?? 'saison').replace(/[^0-9A-Za-z-]+/g, '-');
    downloadText(`adherents-${season}.csv`, toCsv(AdherentsService.ADHERENT_CSV_HEADER, rows));
  }

  /**
   * Bureau : importe un fichier CSV (même colonnes que l'export ; seule « Nom » est obligatoire, l'ordre des colonnes
   * est libre). Les adhérents déjà présents (même nom et prénom) sont mis à jour, les autres ajoutés.
   */
  importAdherentsCsv(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = '';
    if (!file) {
      return;
    }
    file.text().then((text) => {
      const rows = parseCsv(text);
      const header = (rows.shift() ?? []).map(normalizeHeader);
      // Colonne de chaque champ, d'après son nom (plusieurs intitulés acceptés)
      const col = (...names: string[]) => header.findIndex((h) => names.includes(h));
      const c = {
        lastName: col('nom', 'nom de famille', 'last name', 'lastname'),
        firstName: col('prenom', 'first name', 'firstname'),
        email: col('e mail', 'email', 'mail', 'courriel', 'adresse mail', 'adresse e mail'),
        phone: col('telephone', 'tel', 'portable', 'mobile', 'phone'),
        paid: col('cotisation payee', 'cotisation', 'payee', 'paye', 'paid'),
        paidAt: col('date de paiement', 'date paiement', 'date'),
        amount: col('montant', 'amount'),
        comment: col('commentaire', 'commentaires', 'remarque', 'comment'),
        role: col('statut', 'role', 'qualite')
      };
      if (c.lastName < 0) {
        this.state.showToast('Colonne « Nom » introuvable dans la première ligne du fichier');
        return;
      }
      const get = (r: string[], i: number) => (i >= 0 ? (r[i] ?? '').trim() : '');
      // Fiches qui portent encore l'ancien statut « Bureau », exporté « Membre » : ce statut-là ne le remplace pas (la
      // fonction rappelée dans Administration › Comptes et bureau serait effacée). Même rapprochement que le serveur : nom et prénom.
      const key = (lastName: string, firstName?: string | null) => `${lastName.toLowerCase()}\n${(firstName ?? '').toLowerCase()}`;
      const legacyBureau = new Set(this.list.filter((a) => a.role === 'BUREAU').map((a) => key(a.lastName, a.firstName)));
      const roleOf = (r: string[]): AdherentRole | null => {
        const role = AdherentsService.parseRole(get(r, c.role));
        return role === 'MEMBRE' && legacyBureau.has(key(get(r, c.lastName), get(r, c.firstName))) ? null : role;
      };
      const adherents: Adherent[] = rows.map((r) => ({
        lastName: get(r, c.lastName),
        firstName: get(r, c.firstName) || null,
        email: get(r, c.email) || null,
        phone: get(r, c.phone) || null,
        // Colonne absente : null, la cotisation enregistrée n'est pas modifiée
        feePaid: c.paid < 0 ? null : parseYesNo(get(r, c.paid)),
        feePaidAt: parseDateFr(get(r, c.paidAt)),
        feeAmount: parseAmount(get(r, c.amount)),
        comment: get(r, c.comment) || null,
        role: roleOf(r)
      }));
      if (adherents.length === 0) {
        this.state.showToast('Aucun adhérent dans le fichier');
        return;
      }
      if (!window.confirm(`Importer ${plural(adherents.length, 'adhérent')} depuis « ${file.name} » ?\n\nLes adhérents déjà présents `
          + `(même nom et prénom) sont mis à jour, les autres sont ajoutés.`)) {
        return;
      }
      this.api.importAdherents(this.state.dashboard?.season?.id, adherents).subscribe({
        next: (r) => {
          this.loadAdherents();
          this.state.showToast(`Import terminé : ${plural(r.created, 'ajouté')}, ${r.updated} mis à jour`);
        },
        error: (e: HttpErrorResponse) => this.state.onWriteError(e)
      });
    }).catch(() => this.state.showToast('Lecture du fichier impossible'));
  }

  /** Position de la fiche ouverte dans la liste affichée (flèches ‹ ›), -1 si absente (nouvel adhérent) */
  get adherentIndex(): number {
    const id = this.adherentDraft?.id;
    return id === undefined ? -1 : this.visibleAdherents.findIndex((a) => a.id === id);
  }

  /** Flèches ‹ › : adhérent précédent ou suivant, après confirmation si la fiche a été modifiée */
  openSiblingAdherent(delta: -1 | 1): void {
    const d = this.adherentDraft;
    // Nouvel adhérent ou fiche absente de la liste filtrée : pas de voisin (le glissement ne doit pas perdre la saisie)
    if (this.adherentIndex < 0) {
      return;
    }
    const target = this.visibleAdherents[this.adherentIndex + delta];
    const saved = this.list.find((a) => a.id === d?.id);
    const dirty = !!d && !!saved && JSON.stringify({ ...saved }) !== JSON.stringify(d);
    if (target && (!dirty || window.confirm('Abandonner les modifications non enregistrées de cette fiche ?'))) {
      this.openAdherent(target);
    }
  }
}
