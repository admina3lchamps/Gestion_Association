import { UiMotion } from '../models/planning.models';

/**
 * Animations de l'application : UNE seule décision, pour les feuilles de style comme pour le code.
 *
 * Réglage « Animations » de Paramètres › Apparence, gardé par appareil avec le thème (`AppearanceService`) :
 *  - « Automatique » (par défaut) : suit le réglage du système (`prefers-reduced-motion`) — aucune classe ;
 *  - « Activées » : classe `motion-on` sur <html> — on anime même si le système demande de réduire ;
 *  - « Réduites » : classe `motion-reduce` sur <html> — on réduit même s'il ne demande rien.
 * La classe est posée avant Angular par `public/boot.js` (choix gardé dans le navigateur), puis tenue par
 * `AppearanceService` (`applyMotion`).
 *
 * Feuilles de style : une règle « mouvement réduit » s'écrit toujours deux fois, sous
 * `@media (prefers-reduced-motion: reduce) { html:not(.motion-on) … }` et sous `html.motion-reduce …`
 * (règle générale de styles.css : durées ramenées à zéro ; exception du message d'accueil dans redesign.css).
 * Code : `reducedMotion()` avant d'animer, `scrollBehavior()` pour un défilement demandé par le code.
 */
export function applyMotion(choice: UiMotion | undefined | null): void {
  const root = document.documentElement.classList;
  root.toggle('motion-on', choice === 'on');
  root.toggle('motion-reduce', choice === 'reduced');
}

/** Vrai quand les animations sont à réduire : réglage « Réduites », ou « Automatique » sur un système qui le demande. */
export function reducedMotion(): boolean {
  const root = document.documentElement.classList;
  return root.contains('motion-reduce')
    || (!root.contains('motion-on') && typeof matchMedia !== 'undefined' && matchMedia('(prefers-reduced-motion: reduce)').matches);
}

/** Défilement demandé par le code (`scrollTo`, `scrollIntoView`) : progressif, ou immédiat quand les animations sont réduites. */
export function scrollBehavior(): ScrollBehavior {
  return reducedMotion() ? 'auto' : 'smooth';
}
