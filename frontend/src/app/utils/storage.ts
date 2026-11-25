/**
 * Réglages gardés par le navigateur, seul endroit de l'application qui touche à `localStorage` et `sessionStorage`.
 *
 * Les clés s'appellent « org.<nom> » (`org.rail`, `org.appearance.mobile`, `org.hint.<astuce>`…) ; les services ne
 * donnent que le <nom>.
 *
 * `public/boot.js`, chargé avant Angular, lit la clé du thème sous le même nom (il ne peut rien importer).
 */
const PREFIX = 'org.';

class BrowserPrefs {
  constructor(private readonly store: () => Storage) {}

  /** Valeur du réglage, ou `null` s'il n'a jamais été enregistré (ou a été retiré). */
  get(name: string): string | null {
    return this.store().getItem(PREFIX + name);
  }

  set(name: string, value: string): void {
    this.store().setItem(PREFIX + name, value);
  }

  remove(name: string): void {
    this.store().removeItem(PREFIX + name);
  }
}

/** Réglages conservés sur l'appareil (`localStorage`). */
export const localPrefs = new BrowserPrefs(() => localStorage);

/** Réglages de la session du navigateur, perdus à la fermeture de l'onglet (`sessionStorage`). */
export const sessionPrefs = new BrowserPrefs(() => sessionStorage);
