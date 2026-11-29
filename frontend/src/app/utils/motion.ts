import { UiMotion } from '../models/planning.models';

/**
 * Animations de l'application : UNE seule décision, pour les feuilles de style comme pour le code.
 *
 * Réglage « Animations » de Paramètres › Apparence, gardé par appareil avec le thème (`AppearanceService`) :
 *  - « Activées » (par défaut, sur ordinateur comme sur smartphone) : classe `motion-on` sur <html> — on anime même
 *    si le système demande de réduire ;
 *  - « Automatique » : suit le réglage du système (`prefers-reduced-motion`) — aucune classe ;
 *  - « Réduites » : classe `motion-reduce` sur <html> — on réduit même s'il ne demande rien.
 * Ce qui est gardé (`DeviceAppearance`) : `motion` (« on » ou « reduced ») pour « Activées » ou « Réduites »,
 * `motionAuto` pour « Automatique » ; rien tant que la personne n'a pas choisi (`motionModeOf` : « Activées »).
 * La classe est posée avant Angular par `public/boot.js` (choix gardé dans le navigateur, même règle), puis tenue par
 * `AppearanceService` (`applyMotion`).
 *
 * Feuilles de style : une règle « mouvement réduit » s'écrit toujours deux fois, sous
 * `@media (prefers-reduced-motion: reduce) { html:not(.motion-on) … }` et sous `html.motion-reduce …`
 * (règle générale de styles.css : durées ramenées à zéro ; exception du message d'accueil dans redesign.css).
 * Code : `reducedMotion()` avant d'animer, `scrollBehavior()` pour un défilement demandé par le code.
 */
export type MotionMode = 'auto' | UiMotion;

/** Réglage en vigueur d'après ce qui est gardé : « Activées » tant que la personne n'a rien choisi. */
export function motionModeOf(saved: { motion?: unknown; motionAuto?: unknown } | null | undefined): MotionMode {
  if (saved?.motion === 'on' || saved?.motion === 'reduced') {
    return saved.motion;
  }
  return saved?.motionAuto === true ? 'auto' : 'on';
}

export function applyMotion(mode: MotionMode): void {
  const root = document.documentElement.classList;
  root.toggle('motion-on', mode === 'on');
  root.toggle('motion-reduce', mode === 'reduced');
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
