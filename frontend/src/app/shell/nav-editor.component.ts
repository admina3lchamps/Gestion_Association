import { Component, ElementRef, NgZone, OnDestroy, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { ACCOUNTING_TAB, AppStateService, NavDevice } from '../services/app-state.service';
import { NavService, PageDef, SubDef } from '../services/nav.service';
import { IconComponent } from '../components/icon.component';
import { AppSettings } from '../models/planning.models';
import { NavLayoutData, buildNavLayout, moveInNavLayout, navLayoutMoves, navLayoutOrder, navMenuOf } from '../utils/nav-layout';

/** Un menu et les onglets qui y sont rangés sur un appareil (ceux absents de cet appareil ne sont pas listés). */
interface MenuView {
  page: PageDef;
  subs: SubDef[];
  /** Peut recevoir des onglets (faux : Accueil) */
  holds: boolean;
}

interface GroupView {
  id: 'main' | 'staff';
  label: string;
  menus: MenuView[];
}

/** Élément saisi au clavier : l'organisation de l'appareil est modifiée sur un brouillon, enregistré au dépôt. */
interface Grab {
  device: NavDevice;
  key: string;
  origin: NavLayoutData;
  data: NavLayoutData;
}

/** Glisser en cours (souris ou doigt). */
interface Drag {
  device: NavDevice;
  key: string;
  isMenu: boolean;
  label: string;
  pointerId: number;
  touch: boolean;
  x0: number;
  y0: number;
  x: number;
  y: number;
  active: boolean;
  grip: HTMLElement;
  block: HTMLElement;
  ghost?: HTMLElement;
  timer?: ReturnType<typeof setInterval>;
  /** Où l'élément serait déposé : menu d'arrivée (onglet) et élément devant lequel il se place (null : à la fin) */
  target: { menu: string | null; before: string | null } | null;
}

/** Déplacement du pointeur (px) à partir duquel le glisser commence (en deçà : simple clic sur la poignée) */
const DRAG_START_PX = 5;
/** Bord de l'écran (px) où la page défile pendant un glisser, et pas de défilement (px) */
const SCROLL_EDGE_PX = 72;
const SCROLL_STEP_PX = 14;

/**
 * Administration › Accès et affichage : menus et onglets pour tous les utilisateurs — libellés (communs aux deux
 * appareils), ordre des menus et des onglets, menu dans lequel chaque onglet est rangé, onglets masqués (séparément
 * sur ordinateur et sur smartphone).
 *
 * Déplacer : glisser la poignée d'une ligne (souris ou doigt, événements de pointeur : repère d'insertion, défilement
 * près des bords, Échap pour annuler) ; ou, sans glisser : activer la poignée (clic, Entrée, Espace) pour saisir
 * l'élément, flèches haut / bas pour le déplacer, gauche / droite ou la liste « Déplacer vers… » pour le changer de
 * menu, Entrée pour déposer, Échap pour annuler ; la position est annoncée (zone aria-live).
 *
 * Chaque changement est appliqué tout de suite à l'écran, puis envoyé seul au serveur (`navMove`, `navLabel`,
 * `navMask`, `navReset`), dans l'ordre : le serveur l'applique à ce qui est enregistré, et un écran resté sur un état
 * plus ancien ne défait pas les changements d'un autre administrateur. L'identité d'un onglet (adresse, droits) ne
 * change jamais : voir NavService.
 */
@Component({
  selector: '[app-nav-editor]',
  standalone: true,
  imports: [CommonModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './nav-editor.component.html'
})
export class NavEditorComponent implements OnDestroy {
  protected readonly state = inject(AppStateService);
  protected readonly nav = inject(NavService);
  private readonly zone = inject(NgZone);
  private readonly host: ElementRef<HTMLElement> = inject(ElementRef);

  /** Longueur maximale d'un libellé (vérifiée aussi par le serveur) */
  readonly maxLabel = 30;

  // ===== Blocs affichés =====

  private readonly deviceBlocks: { [id in NavDevice]: { id: NavDevice; label: string; hint: string; icon: string } } = {
    desktop: { id: 'desktop', label: 'Ordinateur', hint: 'Menu latéral et ses onglets', icon: 'sidebar' },
    mobile: { id: 'mobile', label: 'Smartphone', hint: 'Barre du bas et onglets en haut de l\'écran', icon: 'phone' }
  };
  private readonly devicesOrder: { [id in NavDevice]: { id: NavDevice; label: string; hint: string; icon: string }[] } = {
    desktop: [this.deviceBlocks.desktop, this.deviceBlocks.mobile],
    mobile: [this.deviceBlocks.mobile, this.deviceBlocks.desktop]
  };

  /** Blocs affichés, celui de l'appareil utilisé en premier (tableaux et objets toujours les mêmes). */
  get devices(): { id: NavDevice; label: string; hint: string; icon: string }[] {
    return this.devicesOrder[this.state.navDevice];
  }

  /** Paramètres : hors menu (ouvert depuis le menu du compte), seuls ses libellés se règlent. */
  readonly accountPage: PageDef = this.nav.pages.find((p) => p.hidden)!;

  otherDevice(device: NavDevice): NavDevice {
    return device === 'mobile' ? 'desktop' : 'mobile';
  }

  deviceName(device: NavDevice): string {
    return device === 'mobile' ? 'smartphone' : 'ordinateur';
  }

  trackDevice = (_: number, d: { id: NavDevice }) => d.id;
  trackGroup = (_: number, g: GroupView) => g.id;
  trackMenu = (_: number, m: MenuView) => m.page.id;
  trackSub = (_: number, s: SubDef) => s.key;
  trackPage = (_: number, p: PageDef) => p.id;

  // ===== Organisation affichée (enregistrée, ou brouillon du déplacement au clavier) =====

  private readonly views: { [device in NavDevice]?: { signature: string; groups: GroupView[] } } = {};

  /** Organisation enregistrée d'un appareil. */
  private saved(device: NavDevice): NavLayoutData {
    return buildNavLayout(this.nav.menuSeeds, this.state.navOrders[device], this.state.navMoves[device]);
  }

  /** Organisation montrée : le brouillon pendant un déplacement au clavier, sinon celle enregistrée. */
  private shown(device: NavDevice): NavLayoutData {
    return this.grab?.device === device ? this.grab.data : this.saved(device);
  }

  /**
   * Groupes (menu principal, « Bureau »), menus et onglets d'un appareil. Les tableaux ne sont recréés que si
   * l'organisation change : des listes `*ngFor` recréées à chaque cycle perdraient des clics (Firefox, Edge).
   */
  groups(device: NavDevice): GroupView[] {
    const source = this.grab?.device === device ? this.grab.data
      : [this.state.navOrders[device], this.state.navMoves[device]];
    const signature = JSON.stringify(source);
    let view = this.views[device];
    if (view?.signature !== signature) {
      const data = this.shown(device);
      const menus = (ids: string[]): MenuView[] => ids.map((id) => {
        const page = this.pageOf(id);
        return { page, holds: this.nav.canHoldTabs(page), subs: this.listed(device, data.tabs[id]) };
      });
      view = { signature, groups: [{ id: 'main', label: 'Menu principal', menus: menus(data.main) }, { id: 'staff', label: 'Bureau', menus: menus(data.staff) }] };
      this.views[device] = view;
    }
    return view.groups;
  }

  /** Onglets proposés pour un appareil : ceux réservés à l'ordinateur ne figurent pas sur smartphone. */
  private listed(device: NavDevice, keys: string[]): SubDef[] {
    return keys.map((key) => this.subOf(key)).filter((s) => device === 'desktop' || !s.desktopOnly);
  }

  private pageOf(id: string): PageDef {
    return this.nav.pages.find((p) => p.id === id)!;
  }

  private subOf(key: string): SubDef {
    return this.nav.pages.flatMap((p) => p.subs).find((s) => s.key === key)!;
  }

  private isMenu(key: string): boolean {
    return this.nav.pages.some((p) => p.id === key);
  }

  /** Libellé affiché d'un menu ou d'un onglet. */
  private labelOfKey(key: string): string {
    return this.isMenu(key) ? this.pageOf(key).label : this.subOf(key).label;
  }

  /** L'organisation d'un appareil n'est plus celle d'origine (bouton « Rétablir l'organisation d'origine »). */
  customised(device: NavDevice): boolean {
    return this.state.navOrders[device].length > 0 || Object.keys(this.state.navMoves[device]).length > 0;
  }

  /** Onglet rangé dans un autre menu que sa rubrique d'origine : rappelé sur sa ligne. */
  originNote(menu: PageDef, sub: SubDef): string {
    return sub.page === menu.id ? '' : `Rubrique d'origine : ${this.pageOf(sub.page).defaultLabel}`;
  }

  // ===== Envoi : un changement à la fois, dans l'ordre =====

  private readonly queue: Partial<AppSettings>[] = [];
  private sending = false;
  /** Message du dernier changement demandé ; une fonction : composé à la réponse, d'après les réglages enregistrés */
  private toast: string | (() => string) = '';

  /** Envoie les changements un par un, dans l'ordre des gestes (deux envois simultanés pourraient être traités dans le désordre). */
  private send(change: Partial<AppSettings>, toast: string | (() => string)): void {
    this.toast = toast;
    this.queue.push(change);
    this.sendNext();
  }

  private sendNext(): void {
    const change = this.sending ? undefined : this.queue.shift();
    if (!change) {
      return;
    }
    this.sending = true;
    this.state.saveSettings(change).subscribe({
      next: (settings) => {
        this.sending = false;
        if (this.queue.length > 0) {
          this.sendNext();
        } else {
          this.state.applySettings(settings);
          this.state.showToast(typeof this.toast === 'function' ? this.toast() : this.toast);
        }
      },
      error: (e: HttpErrorResponse) => {
        this.sending = false;
        this.queue.length = 0;
        // L'écran revient à ce qui est réellement enregistré
        this.state.loadSettings();
        this.state.onWriteError(e);
      }
    });
  }

  // ===== Libellés (communs aux deux appareils) =====

  /**
   * Champ de libellé quitté ou validé : enregistre le libellé saisi ; vide ou identique au libellé d'origine : le
   * libellé d'origine est rétabli.
   */
  saveLabel(input: HTMLInputElement, key: string, def: { label: string; defaultLabel: string }): void {
    const value = input.value.replace(/\s+/g, ' ').trim().slice(0, this.maxLabel);
    const next = value || def.defaultLabel;
    input.value = next;
    if (next === def.label) {
      return;
    }
    const labels = { ...this.state.navLabels };
    if (next === def.defaultLabel) {
      delete labels[key];
    } else {
      labels[key] = next;
    }
    // Appliqué tout de suite ; une lecture des paramètres encore en cours ne doit pas remettre l'ancien libellé
    this.state.settingsEdited();
    this.state.navLabels = labels;
    this.nav.applyLabels();
    this.send({ navLabel: { key, label: next === def.defaultLabel ? '' : next } },
      next === def.defaultLabel ? `Libellé d'origine rétabli : « ${next} »` : `« ${def.defaultLabel} » s'appelle maintenant « ${next} »`);
  }

  /** Échap dans un champ : la saisie en cours est abandonnée. */
  revertLabel(event: Event, def: { label: string }): void {
    event.stopPropagation();
    (event.target as HTMLInputElement).value = def.label;
  }

  /** Bouton « Rétablir le libellé d'origine ». */
  resetLabel(key: string, def: { label: string; defaultLabel: string }): void {
    const labels = { ...this.state.navLabels };
    delete labels[key];
    this.state.settingsEdited();
    this.state.navLabels = labels;
    this.nav.applyLabels();
    this.send({ navLabel: { key, label: '' } }, `Libellé d'origine rétabli : « ${def.defaultLabel} »`);
  }

  // ===== Onglets masqués =====

  /** Seul le changement est envoyé : le serveur l'applique à sa propre liste. */
  private setMask(device: NavDevice, key: string, hidden: boolean, toast: string | (() => string)): void {
    const next = this.state.hiddenNavs[device].filter((k) => k !== key);
    if (hidden) {
      next.push(key);
    }
    this.state.settingsEdited();
    this.state.hiddenNavs = { ...this.state.hiddenNavs, [device]: next };
    this.send({ navMask: { device, key, hidden } }, toast);
  }

  toggleMicrosoft(hidden: boolean): void {
    this.setMask('desktop', this.nav.microsoftKey, hidden, `Menu Microsoft ${hidden ? 'masqué' : 'affiché'} sur ordinateur`);
  }

  toggleBoard(device: NavDevice, key: string, label: string, hidden: boolean): void {
    this.setMask(device, key, hidden, `Vue Tableau de « ${label} » ${hidden ? 'masquée' : 'affichée'} sur ${this.deviceName(device)}`);
  }

  orderBoard(device: NavDevice, key: string, label: string, first: boolean): void {
    const keys = this.state.boardFirst[device].filter((k) => k !== key);
    if (first) keys.push(key);
    this.state.settingsEdited();
    this.state.boardFirst[device] = keys;
    this.send({ boardOrder: { device, key, first } },
      `${first ? 'Tableau' : 'Liste'} en premier pour « ${label} » sur ${this.deviceName(device)}`);
  }

  toggleHidden(device: NavDevice, sub: SubDef, hidden: boolean): void {
    const other = this.otherDevice(device);
    // Réaffiché sur un appareil mais encore masqué sur l'autre : le dire, c'est la cause habituelle d'un onglet « toujours barré »
    const stillMasked = !hidden && this.state.hiddenNavs[other].includes(sub.key);
    const told = `« ${this.nav.labelOfKey(navMenuOf(this.saved(device), sub.key) ?? sub.page)} › ${sub.label} » ${hidden ? 'masqué' : 'affiché'} sur ${this.deviceName(device)}`
      + (stillMasked ? ` — toujours masqué sur ${this.deviceName(other)}` : '');
    const wasOpen = this.state.accountingEnabled;
    this.setMask(device, sub.key, hidden,
      sub.key === ACCOUNTING_TAB ? () => this.accountingTold(device, wasOpen) || told : told);
  }

  /**
   * L'onglet de la comptabilité règle aussi son accès : affiché sur un appareil, elle est ouverte au bureau ; masqué
   * sur les deux, elle lui est fermée (les administrateurs la gardent). Quand le geste l'a ouverte ou fermée — lu dans
   * les réglages que le serveur vient de rendre —, le message le dit ; sinon, vide : le message ordinaire de l'onglet.
   */
  private accountingTold(device: NavDevice, wasOpen: boolean): string {
    const open = this.state.accountingEnabled;
    if (open === wasOpen) {
      return '';
    }
    if (!open) {
      return 'Comptabilité fermée au bureau : son onglet est masqué partout — les administrateurs la gardent';
    }
    const other = this.otherDevice(device);
    return `Comptabilité ouverte au bureau : onglet affiché sur ${this.deviceName(device)}`
      + (this.state.hiddenNavs[other].includes(ACCOUNTING_TAB) ? `, encore masqué sur ${this.deviceName(other)}` : '');
  }

  /** Onglet affiché sur cet appareil mais encore masqué sur l'autre (où il existe) : rappel permanent sur sa ligne. */
  maskedElsewhere(device: NavDevice, sub: SubDef): boolean {
    return this.nav.isMaskable(sub.page) && !sub.desktopOnly && !this.nav.isMasked(sub, device)
      && this.nav.isMasked(sub, this.otherDevice(device));
  }

  // ===== Déplacements : enregistrement =====

  /** Annonce lue par les lecteurs d'écran (zone aria-live) : élément saisi, position, dépôt, annulation */
  announcement = '';

  /** « position 2 sur 6 dans Planning » (onglet) ou « position 3 sur 5 du menu principal » (menu). */
  private position(device: NavDevice, key: string, data: NavLayoutData): string {
    if (this.isMenu(key)) {
      const staff = data.staff.includes(key);
      const group = staff ? data.staff : data.main;
      return `position ${group.indexOf(key) + 1} sur ${group.length} ${staff ? 'du groupe Bureau' : 'du menu principal'}`;
    }
    const menu = navMenuOf(data, key)!;
    const subs = this.listed(device, data.tabs[menu]);
    return `position ${subs.findIndex((s) => s.key === key) + 1} sur ${subs.length} dans ${this.pageOf(menu).label}`;
  }

  /**
   * Applique un déplacement à l'organisation enregistrée de l'appareil (tout de suite à l'écran), puis l'envoie.
   * Sans effet s'il n'est pas permis ou ne change rien.
   */
  private commit(device: NavDevice, key: string, menu: string | null, before: string | null): boolean {
    const from = this.saved(device);
    const next = moveInNavLayout(this.nav.menuSeeds, from, key, menu, before);
    if (!next) {
      return false;
    }
    this.state.settingsEdited();
    this.state.navOrders = { ...this.state.navOrders, [device]: navLayoutOrder(next) };
    this.state.navMoves = { ...this.state.navMoves, [device]: navLayoutMoves(next) };
    const label = this.labelOfKey(key);
    const changedMenu = menu !== null && navMenuOf(from, key) !== menu;
    const text = changedMenu
      ? `« ${label} » rangé dans « ${this.pageOf(menu).label} » sur ${this.deviceName(device)}`
      : `« ${label} » déplacé sur ${this.deviceName(device)} : ${this.position(device, key, next)}`;
    this.announcement = text;
    this.send({ navMove: { device, key, menu, before } }, text);
    return true;
  }

  /** Organisation d'origine d'un appareil, après confirmation. */
  reset(device: NavDevice): void {
    if (!window.confirm(`Rétablir l'organisation d'origine des menus sur ${this.deviceName(device)} ?\n\n`
      + 'Les menus et les onglets reprennent leur ordre d\'origine, et chaque onglet retourne dans son menu d\'origine. '
      + 'Les libellés et les onglets masqués ne changent pas.')) {
      return;
    }
    this.cancelGrab(false);
    this.state.settingsEdited();
    this.state.navOrders = { ...this.state.navOrders, [device]: [] };
    this.state.navMoves = { ...this.state.navMoves, [device]: {} };
    this.send({ navReset: { device } }, `Organisation d'origine rétablie sur ${this.deviceName(device)}`);
  }

  // ===== Déplacement sans glisser : poignée activée (clic, Entrée, Espace), puis flèches =====

  grab?: Grab;
  /** Un glisser vient de se terminer : le clic qui suit sur la poignée ne saisit pas l'élément */
  private suppressClickUntil = 0;

  isGrabbed(device: NavDevice, key: string): boolean {
    return this.grab?.device === device && this.grab.key === key;
  }

  /** Activation de la poignée : saisit l'élément, ou le dépose s'il est déjà saisi. */
  toggleGrab(device: NavDevice, key: string): void {
    if (Date.now() < this.suppressClickUntil) {
      return;
    }
    if (this.isGrabbed(device, key)) {
      this.dropGrab();
      return;
    }
    this.cancelGrab(false);
    const data = this.saved(device);
    this.grab = { device, key, origin: data, data };
    this.announcement = `${this.labelOfKey(key)} saisi, ${this.position(device, key, data)}. Flèches haut et bas pour déplacer`
      + (this.isMenu(key) ? '' : ', gauche et droite pour changer de menu') + ', Entrée pour déposer, Échap pour annuler.';
  }

  /** Touches de la poignée d'un élément saisi. */
  onGripKey(event: KeyboardEvent, device: NavDevice, key: string): void {
    if (!this.isGrabbed(device, key)) {
      return;
    }
    const steps: { [k: string]: 'up' | 'down' | 'left' | 'right' } = { ArrowUp: 'up', ArrowDown: 'down', ArrowLeft: 'left', ArrowRight: 'right' };
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      this.cancelGrab(true);
    } else if (steps[event.key]) {
      event.preventDefault();
      this.stepGrab(steps[event.key]);
    }
  }

  /** Menus qui peuvent recevoir l'onglet saisi, dans l'ordre affiché (liste « Déplacer vers… »). */
  grabTargets(device: NavDevice): PageDef[] {
    const data = this.shown(device);
    return [...data.main, ...data.staff].map((id) => this.pageOf(id)).filter((p) => this.nav.canHoldTabs(p));
  }

  /** L'onglet saisi peut être rangé dans un autre menu. */
  grabMovable(key: string): boolean {
    return !this.isMenu(key) && this.nav.isMovable(this.subOf(key));
  }

  grabMenu(): string {
    return this.grab ? navMenuOf(this.grab.data, this.grab.key) ?? '' : '';
  }

  /** Liste « Déplacer vers… » : l'onglet saisi passe à la fin du menu choisi. */
  grabTo(menu: string): void {
    if (this.grab && menu !== this.grabMenu()) {
      this.moveGrab(menu, null);
    }
  }

  /** Flèche : une place plus haut ou plus bas (en passant au menu voisin au bout d'un menu), ou menu précédent / suivant. */
  private stepGrab(step: 'up' | 'down' | 'left' | 'right'): void {
    const grab = this.grab!;
    const { device, key, data } = grab;
    if (this.isMenu(key)) {
      const group = data.staff.includes(key) ? data.staff : data.main;
      const at = group.indexOf(key);
      if (step === 'up' && at > 0) {
        this.moveGrab(null, group[at - 1]);
      } else if (step === 'down' && at < group.length - 1) {
        this.moveGrab(null, group[at + 2] ?? null);
      } else {
        this.announcement = `${this.labelOfKey(key)} : ${this.position(device, key, data)}`;
        this.refocus();
      }
      return;
    }
    const menu = navMenuOf(data, key)!;
    const subs = this.listed(device, data.tabs[menu]);
    const at = subs.findIndex((s) => s.key === key);
    if (step === 'up' && at > 0) {
      this.moveGrab(menu, subs[at - 1].key);
      return;
    }
    if (step === 'down' && at < subs.length - 1) {
      // Devant l'onglet qui suit le suivant ; s'il n'y en a pas : à la fin du menu
      this.moveGrab(menu, subs[at + 2]?.key ?? null);
      return;
    }
    const targets = this.grabTargets(device).map((p) => p.id as string);
    const neighbour = targets[targets.indexOf(menu) + (step === 'up' || step === 'left' ? -1 : 1)];
    if (!neighbour || !this.grabMovable(key)) {
      this.announcement = this.grabMovable(key) ? `${this.labelOfKey(key)} : ${this.position(device, key, data)}`
        : `${this.labelOfKey(key)} reste dans ${this.pageOf(menu).label}`;
      this.refocus();
      return;
    }
    // Vers le bas : en tête du menu suivant ; sinon : à la fin du menu voisin
    this.moveGrab(neighbour, step === 'down' ? this.listed(device, data.tabs[neighbour])[0]?.key ?? null : null);
  }

  private moveGrab(menu: string | null, before: string | null): void {
    const grab = this.grab!;
    const next = moveInNavLayout(this.nav.menuSeeds, grab.data, grab.key, menu, before);
    if (next) {
      grab.data = next;
    }
    this.announcement = `${this.labelOfKey(grab.key)} : ${this.position(grab.device, grab.key, grab.data)}`;
    this.refocus();
  }

  /** La ligne déplacée est recréée à sa nouvelle place : la poignée reprend le focus. */
  private refocus(): void {
    const grab = this.grab;
    if (grab) {
      setTimeout(() => this.grip(grab.device, grab.key)?.focus());
    }
  }

  private grip(device: NavDevice, key: string): HTMLElement | null {
    return this.host.nativeElement.querySelector<HTMLElement>(`[data-device="${device}"] [data-key="${key}"] .nav-ed-grip`);
  }

  /** Dépose l'élément saisi à la place où il a été amené. */
  dropGrab(): void {
    const grab = this.grab;
    if (!grab) {
      return;
    }
    this.grab = undefined;
    const { device, key, data } = grab;
    const list = this.isMenu(key) ? (data.staff.includes(key) ? data.staff : data.main) : data.tabs[navMenuOf(data, key)!];
    const menu = this.isMenu(key) ? null : navMenuOf(data, key)!;
    if (!this.commit(device, key, menu, list[list.indexOf(key) + 1] ?? null)) {
      this.announcement = `${this.labelOfKey(key)} déposé à sa place : ${this.position(device, key, data)}`;
    }
    setTimeout(() => this.grip(device, key)?.focus());
  }

  /** Abandonne le déplacement au clavier : l'organisation enregistrée est de nouveau affichée. */
  cancelGrab(announce: boolean): void {
    const grab = this.grab;
    if (!grab) {
      return;
    }
    this.grab = undefined;
    if (announce) {
      this.announcement = `Déplacement de ${this.labelOfKey(grab.key)} annulé`;
      setTimeout(() => this.grip(grab.device, grab.key)?.focus());
    }
  }

  // ===== Glisser-déposer à la souris ou au doigt (événements de pointeur, hors détection de changements) =====

  private drag?: Drag;
  private readonly onPointerMove = (e: PointerEvent) => this.dragMove(e);
  private readonly onPointerUp = (e: PointerEvent) => this.dragEnd(e, true);
  private readonly onPointerCancel = (e: PointerEvent) => this.dragEnd(e, false);
  private readonly onDragKey = (e: KeyboardEvent) => {
    if (e.key === 'Escape' && this.drag) {
      e.preventDefault();
      e.stopPropagation();
      const label = this.drag.label;
      const active = this.drag.active;
      this.stopDrag();
      if (active) {
        this.suppressClickUntil = Date.now() + 400;
        this.zone.run(() => this.announcement = `Déplacement de ${label} annulé`);
      }
    }
  };

  /** Appui sur une poignée : le glisser commence dès que le pointeur s'éloigne (sinon c'est un clic, voir {@link toggleGrab}). */
  onGripDown(event: PointerEvent, device: NavDevice, key: string): void {
    if (this.drag || (event.pointerType === 'mouse' && event.button !== 0)) {
      return;
    }
    const grip = event.currentTarget as HTMLElement;
    const block = grip.closest<HTMLElement>('.nav-ed-device');
    if (!block) {
      return;
    }
    this.drag = {
      device, key, isMenu: this.isMenu(key), label: this.labelOfKey(key), pointerId: event.pointerId, touch: event.pointerType !== 'mouse',
      x0: event.clientX, y0: event.clientY, x: event.clientX, y: event.clientY, active: false, grip, block, target: null
    };
    try {
      grip.setPointerCapture(event.pointerId);
    } catch {
      // pointeur déjà relâché : le glisser ne commencera pas
    }
    this.zone.runOutsideAngular(() => {
      grip.addEventListener('pointermove', this.onPointerMove);
      grip.addEventListener('pointerup', this.onPointerUp);
      grip.addEventListener('pointercancel', this.onPointerCancel);
      document.addEventListener('keydown', this.onDragKey, true);
    });
  }

  private dragMove(event: PointerEvent): void {
    const drag = this.drag;
    if (!drag || event.pointerId !== drag.pointerId) {
      return;
    }
    drag.x = event.clientX;
    drag.y = event.clientY;
    if (!drag.active) {
      if (Math.hypot(drag.x - drag.x0, drag.y - drag.y0) < DRAG_START_PX) {
        return;
      }
      this.startDrag(drag);
    }
    event.preventDefault();
    this.follow(drag);
  }

  private startDrag(drag: Drag): void {
    drag.active = true;
    if (this.grab) {
      this.zone.run(() => this.cancelGrab(false));
    }
    document.documentElement.classList.add('reorder-dragging');
    window.getSelection()?.removeAllRanges();
    this.source(drag)?.classList.add('nav-ed-dragging');
    drag.block.classList.add('nav-ed-active');
    // L'étiquette de l'élément suit le pointeur (texte seul, jamais de HTML)
    const ghost = document.createElement('div');
    ghost.className = 'nav-ed-ghost';
    ghost.textContent = drag.label;
    ghost.setAttribute('aria-hidden', 'true');
    this.host.nativeElement.appendChild(ghost);
    drag.ghost = ghost;
    if (drag.touch) {
      navigator.vibrate?.(25);
    }
    // Liste plus haute que l'écran : la page défile tant que le pointeur reste près d'un bord
    drag.timer = setInterval(() => {
      const bottom = window.innerHeight - SCROLL_EDGE_PX - (this.state.navDevice === 'mobile' ? 60 : 0);
      const step = drag.y < SCROLL_EDGE_PX + 40 ? -SCROLL_STEP_PX : drag.y > bottom ? SCROLL_STEP_PX : 0;
      if (step !== 0) {
        const before = window.scrollY;
        window.scrollBy(0, step);
        if (window.scrollY !== before) {
          this.follow(drag);
        }
      }
    }, 16);
  }

  /** Ligne (onglet) ou bloc (menu avec ses onglets) de l'élément déplacé. */
  private source(drag: Drag): HTMLElement | null {
    const row = drag.grip.closest<HTMLElement>('.nav-ed-row');
    return drag.isMenu ? row?.closest<HTMLElement>('.nav-ed-menu') ?? null : row;
  }

  /** L'étiquette suit le pointeur ; l'endroit où l'élément serait déposé est calculé et montré par le repère. */
  private follow(drag: Drag): void {
    if (drag.ghost) {
      drag.ghost.style.transform = `translate(${Math.round(drag.x + 12)}px, ${Math.round(drag.y + 8)}px)`;
    }
    const marker = drag.block.querySelector<HTMLElement>('.nav-ed-marker');
    const found = this.dropAt(drag);
    if (found !== undefined) {
      drag.target = found?.target ?? null;
      if (marker) {
        if (found) {
          const origin = drag.block.getBoundingClientRect();
          marker.style.top = `${Math.round(found.y - origin.top)}px`;
          marker.style.left = `${Math.round(found.left - origin.left)}px`;
          marker.style.width = `${Math.round(found.width)}px`;
        }
        marker.hidden = !found;
      }
      drag.ghost?.classList.toggle('nav-ed-refused', !found);
    }
  }

  /**
   * Endroit où l'élément serait déposé d'après la position du pointeur : cible, et place du repère (bord haut ou bas
   * d'une ligne). null : dépôt refusé ici ; undefined : entre deux lignes, la cible précédente est gardée.
   */
  private dropAt(drag: Drag): { target: { menu: string | null; before: string | null }; y: number; left: number; width: number } | null | undefined {
    const el = document.elementFromPoint(drag.x, drag.y);
    const block = el?.closest<HTMLElement>('.nav-ed-device');
    if (!el || block !== drag.block) {
      // Hors du bloc de cet appareil : rien n'est déposé
      return null;
    }
    const data = this.saved(drag.device);
    const menuEl = el.closest<HTMLElement>('.nav-ed-menu');
    if (!menuEl) {
      return undefined;
    }
    const menuId = menuEl.dataset['menu'];
    if (!menuId) {
      return null; // Le menu fixe Microsoft ne reçoit ni menu ni onglet.
    }
    if (drag.isMenu) {
      // Un menu se range parmi les menus de son groupe, devant ou derrière celui que survole le pointeur
      const group = data.staff.includes(drag.key) ? data.staff : data.main;
      if (!group.includes(menuId)) {
        return null;
      }
      const rect = menuEl.getBoundingClientRect();
      const after = drag.y > rect.top + rect.height / 2;
      const others = group.filter((id) => id !== drag.key);
      const before = menuId === drag.key ? group[group.indexOf(menuId) + 1] ?? null
        : after ? others[others.indexOf(menuId) + 1] ?? null : menuId;
      if (before === (group[group.indexOf(drag.key) + 1] ?? null)) {
        // Sa place actuelle : rien à déposer
        return null;
      }
      return { target: { menu: null, before }, y: after ? rect.bottom : rect.top, left: rect.left + 8, width: rect.width - 16 };
    }
    const menu = this.pageOf(menuId);
    const current = navMenuOf(data, drag.key);
    if (!this.nav.canHoldTabs(menu) || (menuId !== current && !this.nav.isMovable(this.subOf(drag.key)))) {
      return null;
    }
    // Onglets du menu survolé, sans celui qu'on déplace ; ceux absents de cet appareil gardent leur place
    const keys = data.tabs[menuId].filter((key) => key !== drag.key);
    const row = el.closest<HTMLElement>('.nav-ed-row');
    const rowKey = row?.dataset['key'] ?? '';
    let before: string | null;
    let anchor: HTMLElement;
    let below: boolean;
    if (row && row.classList.contains('tab') && rowKey !== drag.key) {
      const rect = row.getBoundingClientRect();
      below = drag.y > rect.top + rect.height / 2;
      before = below ? keys[keys.indexOf(rowKey) + 1] ?? null : rowKey;
      anchor = row;
    } else if (row && row.classList.contains('tab')) {
      // Sur sa propre ligne : sa place actuelle
      return null;
    } else if (row) {
      // Sur la ligne du menu : en tête de ses onglets
      before = keys[0] ?? null;
      anchor = row;
      below = true;
    } else {
      // Sous les onglets (menu vide, marge) : à la fin
      before = null;
      anchor = menuEl;
      below = true;
    }
    const full = data.tabs[menuId];
    if (menuId === current && before === (full[full.indexOf(drag.key) + 1] ?? null)) {
      return null;
    }
    const rect = anchor.getBoundingClientRect();
    const rows = menuEl.getBoundingClientRect();
    return { target: { menu: menuId, before }, y: below ? rect.bottom : rect.top, left: rows.left + 34, width: rows.width - 46 };
  }

  private dragEnd(event: PointerEvent, drop: boolean): void {
    const drag = this.drag;
    if (!drag || event.pointerId !== drag.pointerId) {
      return;
    }
    const target = drag.active && drop ? drag.target : null;
    const active = drag.active;
    this.stopDrag();
    if (active) {
      // Le clic qui termine un glisser ne saisit pas l'élément
      this.suppressClickUntil = Date.now() + 400;
      if (event.cancelable) {
        event.preventDefault();
      }
      this.zone.run(() => {
        if (target) {
          this.commit(drag.device, drag.key, target.menu, target.before);
        } else {
          this.announcement = `${drag.label} n'a pas été déplacé`;
        }
      });
    }
  }

  /** Fin du glisser, déposé ou non : écoutes, étiquette, repère et défilement retirés. */
  private stopDrag(): void {
    const drag = this.drag;
    if (!drag) {
      return;
    }
    this.drag = undefined;
    clearInterval(drag.timer);
    drag.grip.removeEventListener('pointermove', this.onPointerMove);
    drag.grip.removeEventListener('pointerup', this.onPointerUp);
    drag.grip.removeEventListener('pointercancel', this.onPointerCancel);
    document.removeEventListener('keydown', this.onDragKey, true);
    try {
      drag.grip.releasePointerCapture(drag.pointerId);
    } catch {
      // capture déjà perdue
    }
    drag.ghost?.remove();
    document.documentElement.classList.remove('reorder-dragging');
    drag.block.classList.remove('nav-ed-active');
    this.host.nativeElement.querySelectorAll('.nav-ed-dragging').forEach((el) => el.classList.remove('nav-ed-dragging'));
    const marker = drag.block.querySelector<HTMLElement>('.nav-ed-marker');
    if (marker) {
      marker.hidden = true;
    }
  }

  /** Menu contextuel de l'appui long sur une poignée (smartphone) : il interromprait le glisser. */
  onGripContextMenu(event: Event): void {
    if (this.drag) {
      event.preventDefault();
    }
  }

  ngOnDestroy(): void {
    this.stopDrag();
  }
}
