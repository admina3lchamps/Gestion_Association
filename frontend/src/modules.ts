import type { Type } from '@angular/core';

/**
 * Écrans facultatifs du site et de l'application Android. Pour ne pas construire un écran,
 * remplacer son chargeur par null, par exemple « 'resources:notes': null, ». Ne pas supprimer la clé.
 * Angular inclut les dépendances de chaque écran retenu et partage celles utilisées par plusieurs écrans.
 * Cette sélection ne change ni les données, ni les droits, ni les services du serveur.
 */
type Screen = 'bureau:accounting' | 'bureau:gym' | 'resources:stocks' | 'resources:notes' | 'comms:chat';
export type ScreenLoader = () => Promise<Type<unknown>>;

export const MODULES: Readonly<Record<Screen, ScreenLoader | null>> = {
  'bureau:accounting': () => import('./app/tabs/accounting-tab.component').then(m => m.AccountingTabComponent),
  'bureau:gym': () => import('./app/tabs/gym-tab.component').then(m => m.GymTabComponent),
  'resources:stocks': () => import('./app/tabs/stocks-tab.component').then(m => m.StocksTabComponent),
  'resources:notes': () => import('./app/tabs/notes-tab.component').then(m => m.NotesTabComponent),
  'comms:chat': () => import('./app/pages/chat-page.component').then(m => m.ChatPageComponent)
};

/** undefined : écran du socle ; null : écran non construit. */
export function screenLoader(key: string): ScreenLoader | null | undefined {
  return Object.hasOwn(MODULES, key) ? MODULES[key as Screen] : undefined;
}
