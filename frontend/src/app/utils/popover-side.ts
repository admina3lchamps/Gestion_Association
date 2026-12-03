/**
 * Liste ancrée à son bouton (liste à choix multiples de la comptabilité). Elle est souvent plus large que lui — bien
 * plus quand le téléphone agrandit le texte sans agrandir la mise en page —, et le bouton n'est pas toujours du même
 * côté de l'écran : la liste part donc du bord du bouton d'où l'écran lui laisse le plus de place, et ne dépasse pas
 * cette place. Jamais hors de l'écran.
 */

/** Pose sur `holder` la classe `from-left` et la variable `--popover-room` (px) d'après la place du bouton. */
export function placeBeside(holder: HTMLElement, toggle: HTMLElement, margin = 12): void {
  const box = toggle.getBoundingClientRect();
  const width = document.documentElement.clientWidth;
  // Du bord gauche du bouton quand l'écran laisse plus de place de ce côté ; du droit sinon — et à place égale
  const fromLeft = width - box.left > box.right + 1;
  const room = `${Math.max(0, Math.floor((fromLeft ? width - box.left : box.right) - margin))}px`;
  // Appelée à chaque passe tant que la liste est dépliée : rien n'est écrit si rien n'a changé
  if (holder.classList.contains('from-left') !== fromLeft) {
    holder.classList.toggle('from-left', fromLeft);
  }
  if (holder.style.getPropertyValue('--popover-room') !== room) {
    holder.style.setProperty('--popover-room', room);
  }
}
