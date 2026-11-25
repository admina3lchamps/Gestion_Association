import { Component, Input } from '@angular/core';
import { DomSanitizer, SafeHtml } from '@angular/platform-browser';
import { LINE_ICONS } from '../icons/line-icons';

/** Noms historiques (onglets) -> icône au trait de la maquette. */
const ALIASES: { [name: string]: string } = {
  planning: 'calendar', members: 'check', adherents: 'users', cr: 'note', stocks: 'box', polls: 'poll', gym: 'dumbbell',
  events: 'calendar', admin: 'key', history: 'history', sharepoint: 'cloud', messages: 'msg', settings: 'sliders',
  user: 'user', lock: 'lock', bell: 'bell', plus: 'plus', alert: 'alert', mail: 'msg', notes: 'edit',
  upcoming: 'clock', todo: 'list', docs: 'file', people: 'users', resources: 'folder', comms: 'chat', bureau: 'briefcase',
  timeline: 'gantt'
};

/**
 * Icône au trait (couleur du texte) : jeu d'icônes de l'interface (icons/line-icons.ts). Un nom inconnu n'affiche rien.
 */
@Component({
  selector: 'app-icon',
  standalone: true,
  template: `@if (svg; as html) {<span class="icon-svg" [innerHTML]="html" aria-hidden="true"></span>}`,
  styles: [`
    :host { display: inline-flex; align-items: center; justify-content: center; line-height: 1; vertical-align: -0.15em; flex: none; }
    .icon-svg { display: inline-flex; width: 1.25em; height: 1.25em; }
    .icon-svg ::ng-deep svg { width: 100%; height: 100%; }
    :host(.sm) .icon-svg { width: 1em; height: 1em; }
  `]
})
export class IconComponent {
  /** Nom de l'icône : clé de LINE_ICONS ou alias ci-dessus */
  @Input({ required: true }) name!: string;

  private static readonly cache = new Map<string, SafeHtml | null>();

  constructor(private sanitizer: DomSanitizer) {}

  get svg(): SafeHtml | null {
    let html = IconComponent.cache.get(this.name);
    if (html === undefined) {
      const line = LINE_ICONS[this.name] ?? LINE_ICONS[ALIASES[this.name]];
      const raw = line
        ? `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">${line}</svg>`
        : undefined;
      html = raw ? this.sanitizer.bypassSecurityTrustHtml(raw) : null;
      IconComponent.cache.set(this.name, html);
    }
    return html;
  }
}
