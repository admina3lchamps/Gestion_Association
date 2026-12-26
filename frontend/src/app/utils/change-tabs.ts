/**
 * Historique des modifications : onglet d'origine d'une modification, déduit de son libellé.
 * Le serveur n'enregistre que le libellé (« Modification de la tâche … », « Présence de … ») ;
 * l'onglet sert uniquement au filtre « Onglet » de l'onglet Historique.
 */

/** Onglets d'origine possibles, dans l'ordre d'affichage du filtre. */
export const CHANGE_TABS = ['Planning', 'À faire', 'Présences', 'Adhérents', 'Événements', 'Administratif', 'Stocks', 'Sondages', 'Gym', 'CR', 'Notes', 'Messagerie', 'Messages', 'Saisons', 'Réglages', 'Données', 'Autre'] as const;

/**
 * Onglet d'origine d'une modification d'après son libellé ; les préfixes « Annulation : » (éventuellement répétés)
 * sont ignorés. Libellé non reconnu : « Autre ».
 * Les libellés testés ici doivent rester cohérents avec ceux écrits par le serveur (appels à `changeLog.record(…)` dans les contrôleurs, ex. PlanningController).
 */
export function tabOfChangeLabel(label: string): string {
  let l = label.trim();
  while (l.startsWith('Annulation : ')) {
    l = l.substring('Annulation : '.length);
  }
  l = l.toLowerCase();
  if (l.startsWith('stocks :')) return 'Stocks';
  if (l.startsWith('gym :')) return 'Gym';
  if (l.startsWith('sondages :')) return 'Sondages';
  if (l.startsWith('notes :')) return 'Notes';
  if (l.startsWith('messagerie :')) return 'Messagerie';
  // Mentions des réglages (SettingsService, OrganizationSettingsService) : avant les tests sur un mot du libellé
  if (l.startsWith('menus') || /^identité de l['’]association/.test(l) || l.startsWith('logo ')) return 'Réglages';
  if (l.startsWith('à faire')) return 'À faire';
  if (l.startsWith('adhérents')) return 'Adhérents';
  if (/^(ajout|modification|suppression) de la tâche/.test(l)) return 'Planning';
  if (/^(création|modification|suppression) de l['’]événement/.test(l)) return 'Événements';
  // Membres : ajout, renommage et retrait d'un participant (bureau) ; désactivation, réactivation, remplacement,
  // suppression et transfert de la charge d'un membre (administrateurs : MemberAdminService)
  if (/^(ajout|modification|retrait|désactivation|réactivation|remplacement|suppression) du membre/.test(l)
    || l.startsWith('transfert de la charge') || l.startsWith('présence')) return 'Présences';
  if (/^(ajout|modification|suppression) du contact/.test(l)) return 'Administratif';
  if (/de l['’]entrée administrative/.test(l)) return 'Administratif';
  if (/^(ajout|modification|suppression) du compte administratif/.test(l)) return 'Administratif';
  if (l.includes('catégorie administrative')) return 'Administratif';
  if (/^(ajout|modification|suppression) du compte rendu/.test(l)) return 'CR';
  if (/^(ajout|modification|suppression) du message/.test(l)) return 'Messages';
  if (l.startsWith('import des données') || l.startsWith('purge rgpd') || /^\d+ tentatives? de connexion/.test(l)) return 'Données';
  if (/^(création|suppression) de la saison/.test(l)) return 'Saisons';
  return 'Autre';
}
