-- Adhérents : statut dans l'association (ADHERENT : simple adhérent, MEMBRE : membre actif, BUREAU : membre du
-- bureau) et, pour le bureau, sa fonction (Président·e, Secrétaire, Trésorier·e…, texte libre).
ALTER TABLE adherents ADD COLUMN role VARCHAR(20) DEFAULT 'ADHERENT' NOT NULL;
ALTER TABLE adherents ADD COLUMN bureau_function VARCHAR(100);

-- Premier remplissage : un adhérent inscrit comme « Membre » dans l'onglet Membres de la même saison (même nom,
-- « Prénom Nom » ou « Nom Prénom », sans tenir compte des majuscules) devient MEMBRE. Le bureau complète ensuite.
UPDATE adherents SET role = 'MEMBRE'
WHERE EXISTS (
    SELECT 1 FROM members m
    WHERE m.season_id = adherents.season_id
      AND m.category = 'MEMBRE'
      AND (LOWER(m.name) = LOWER(COALESCE(adherents.first_name || ' ', '') || adherents.last_name)
        OR LOWER(m.name) = LOWER(adherents.last_name || COALESCE(' ' || adherents.first_name, '')))
);
