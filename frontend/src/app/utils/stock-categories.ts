/** Catégorie de stock proposée dans l'onglet « Stocks », avec ses sous-catégories. */
export interface StockCategory {
  name: string;
  subcategories: string[];
}

/**
 * Catégories et sous-catégories proposées pour le matériel et les stocks d'une association (buvette, repas, fêtes,
 * ateliers, sport…). La liste est une aide à la saisie : une catégorie ou une sous-catégorie absente peut être
 * ajoutée depuis la fiche d'un article (« Nouvelle catégorie… »).
 */
export const STOCK_CATEGORIES: StockCategory[] = [
  { name: 'Boissons', subcategories: [
    'Boissons alcoolisées', 'Boissons non alcoolisées', 'Boissons chaudes (café, thé, chocolat)', 'Eau', 'Sirops & concentrés'] },
  { name: 'Alimentation', subcategories: [
    'Sucré', 'Salé', 'Condiments & sauces', 'Épicerie de base (farine, sucre, huile…)', 'Produits frais', 'Surgelés'] },
  { name: 'Vaisselle', subcategories: [
    'Assiettes', 'Verres', 'Gobelets réutilisables', 'Tasses & mugs', 'Bols', 'Couverts', 'Couverts de service',
    'Plats & saladiers', 'Plateaux', 'Pichets & carafes'] },
  { name: 'Jetable & emballages', subcategories: [
    'Vaisselle jetable', 'Serviettes en papier', 'Nappes', 'Barquettes & sachets', 'Papier alu, film & essuie-tout',
    'Sacs-poubelle'] },
  { name: 'Appareils de cuisine', subcategories: [
    'Gaufriers', 'Crêpières', 'Cafetières & percolateurs', 'Bouilloires', 'Friteuses', 'Barbecues & planchas',
    'Réchauds & plaques', 'Machines (hot-dog, barbe à papa, pop-corn)', 'Réfrigérateurs & glacières'] },
  { name: 'Ustensiles de cuisine', subcategories: [
    'Casseroles & marmites', 'Poêles', 'Louches & spatules', 'Couteaux & planches', 'Bacs & bassines',
    'Thermos & fontaines'] },
  { name: 'Mobilier & installation', subcategories: [
    'Tables', 'Chaises & bancs', 'Barnums & tonnelles', 'Parasols', 'Barrières & signalétique'] },
  { name: 'Électricité, son & lumière', subcategories: [
    'Rallonges & multiprises', 'Éclairage', 'Guirlandes lumineuses', 'Sono & micros', 'Vidéoprojecteur & écran'] },
  { name: 'Animation & jeux', subcategories: [
    'Jeux', 'Loto & tombola', 'Lots & cadeaux', 'Déguisements', 'Maquillage', 'Instruments de musique'] },
  { name: 'Décoration', subcategories: [
    'Décorations de fête', 'Décorations de Noël', 'Ballons', 'Banderoles & affiches', 'Tissus & nappes décoratives'] },
  { name: 'Loisirs créatifs', subcategories: [
    'Feutres', 'Crayons', 'Peinture', 'Pinceaux', 'Papier & carton', 'Colle & ciseaux'] },
  { name: 'Sport & gym', subcategories: ['Tapis', 'Ballons', 'Petit matériel'] },
  { name: 'Papeterie & caisse', subcategories: [
    'Papier & enveloppes', 'Tickets & carnets', 'Caisse & monnaie', 'Encre & imprimante'] },
  { name: 'Entretien & hygiène', subcategories: [
    'Produits d\'entretien', 'Éponges & torchons', 'Balais & serpillières', 'Savon & gel hydroalcoolique',
    'Papier toilette'] },
  { name: 'Sécurité & secours', subcategories: [
    'Trousse de secours', 'Extincteurs', 'Gilets & signalisation'] },
  { name: 'Outillage & bricolage', subcategories: [
    'Outils', 'Visserie & fixations', 'Adhésifs, ficelle & colliers'] },
  { name: 'Autre', subcategories: [] }
];
