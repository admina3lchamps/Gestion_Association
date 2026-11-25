/**
 * Ordre complet d'une liste après le déplacement d'une ligne dans sa partie affichée (liste filtrée) : les lignes
 * affichées prennent leur nouvel ordre aux places qu'elles occupaient ; les lignes masquées ne bougent pas.
 */
export function mergeVisibleOrder(allIds: number[], visibleOrder: number[]): number[] {
  const visible = new Set(visibleOrder);
  let next = 0;
  return allIds.map((id) => (visible.has(id) ? visibleOrder[next++] : id));
}
