import { Pipe, PipeTransform } from '@angular/core';

import { keepUnits } from '../utils/typography';

/**
 * Phrase composée par le serveur, à l'affichage : un nombre n'y est pas séparé de son unité par un retour à la ligne
 * (« paiement de 25,00 € », « plus de 8 jours », « 10 Mo au plus ») — `{{ c.label | keepUnits }}`. Affichage
 * seulement : la donnée n'est pas modifiée (ce qui la compare ou la renvoie au serveur lit toujours le texte d'origine).
 * Les textes composés par l'écran, eux, portent l'espace insécable à la source (`utils/typography.ts`).
 */
@Pipe({ name: 'keepUnits', standalone: true })
export class KeepUnitsPipe implements PipeTransform {
  transform(text: string | null | undefined): string {
    return text ? keepUnits(text) : '';
  }
}
