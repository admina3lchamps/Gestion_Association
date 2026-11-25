-- V32 : catégories de tâches du planning (Finances, Achats, Communication, Préparation, Déclarations, Animation, ou
-- une catégorie créée par le bureau). Sans catégorie : affichée dans « Autres » (tâche « Jour J » : en tête de l'événement).
ALTER TABLE planning_tasks ADD COLUMN category VARCHAR(60);

-- Classement initial des tâches existantes d'après leur intitulé : la première règle qui correspond l'emporte, les
-- tâches « Jour J » et celles qui ne correspondent à aucune règle restent sans catégorie. À corriger ensuite dans la
-- fiche de chaque tâche.
UPDATE planning_tasks SET category = 'Déclarations'
WHERE category IS NULL AND (dayjtask IS NULL OR dayjtask = FALSE) AND description NOT LIKE '%JOUR J%' AND (
       LOWER(description) LIKE '%déclar%' OR LOWER(description) LIKE '%declar%' OR LOWER(description) LIKE '%sacem%'
    OR LOWER(description) LIKE '%service-public%' OR LOWER(description) LIKE '%préfecture%' OR LOWER(description) LIKE '%prefecture%'
    OR LOWER(description) LIKE '%assurance%' OR LOWER(description) LIKE '%procès verbal%' OR LOWER(description) LIKE '%proces verbal%'
    OR LOWER(description) LIKE '%procès-verbal%' OR LOWER(description) LIKE '%autorisation%' OR LOWER(description) LIKE 'fal %');

UPDATE planning_tasks SET category = 'Finances'
WHERE category IS NULL AND (dayjtask IS NULL OR dayjtask = FALSE) AND description NOT LIKE '%JOUR J%' AND (
       LOWER(description) LIKE '%financ%' OR LOWER(description) LIKE '%caisse%' OR LOWER(description) LIKE '%monnaie%'
    OR LOWER(description) LIKE '%chèque%' OR LOWER(description) LIKE '%cheque%' OR LOWER(description) LIKE '%espèces%'
    OR LOWER(description) LIKE '%especes%' OR LOWER(description) LIKE '%banque%' OR LOWER(description) LIKE '%factur%'
    OR LOWER(description) LIKE '%paiement%' OR LOWER(description) LIKE '%payer%' OR LOWER(description) LIKE '%subvention%'
    OR LOWER(description) LIKE '%budget%' OR LOWER(description) LIKE '%devis%' OR LOWER(description) LIKE '%rembours%'
    OR LOWER(description) LIKE '%tarif%' OR LOWER(description) LIKE '%cotisation%' OR LOWER(description) LIKE '%trésor%'
    OR LOWER(description) LIKE '%tresor%');

UPDATE planning_tasks SET category = 'Communication'
WHERE category IS NULL AND (dayjtask IS NULL OR dayjtask = FALSE) AND description NOT LIKE '%JOUR J%' AND (
       LOWER(description) LIKE '%flyer%' OR LOWER(description) LIKE '%affich%' OR LOWER(description) LIKE '%annonce%'
    OR LOWER(description) LIKE '%article%' OR LOWER(description) LIKE '%message%'
    OR LOWER(description) LIKE '%mail%' OR LOWER(description) LIKE '%facebook%' OR LOWER(description) LIKE '%invit%'
    OR LOWER(description) LIKE '%communi%' OR LOWER(description) LIKE '%publi%' OR LOWER(description) LIKE '%photo%'
    OR LOWER(description) LIKE '%presse%' OR LOWER(description) LIKE '%banderole%' OR LOWER(description) LIKE '%convocation%'
    OR LOWER(description) LIKE '%panneau%' OR LOWER(description) LIKE '%whatsapp%' OR LOWER(description) LIKE '%site internet%');

UPDATE planning_tasks SET category = 'Achats'
WHERE category IS NULL AND (dayjtask IS NULL OR dayjtask = FALSE) AND description NOT LIKE '%JOUR J%' AND (
       LOWER(description) LIKE '%achat%' OR LOWER(description) LIKE '%achet%' OR LOWER(description) LIKE '%command%'
    OR LOWER(description) LIKE '%courses%' OR LOWER(description) LIKE '%fournisseur%' OR LOWER(description) LIKE '%boisson%'
    OR LOWER(description) LIKE '%traiteur%' OR LOWER(description) LIKE '%bière%' OR LOWER(description) LIKE '%biere%'
    OR LOWER(description) LIKE '%boulang%' OR LOWER(description) LIKE '%boucher%' OR LOWER(description) LIKE '%lots%');

UPDATE planning_tasks SET category = 'Animation'
WHERE category IS NULL AND (dayjtask IS NULL OR dayjtask = FALSE) AND description NOT LIKE '%JOUR J%' AND (
       LOWER(description) LIKE '%orchestre%' OR LOWER(description) LIKE '%troupe%' OR LOWER(description) LIKE '%animat%'
    OR LOWER(description) LIKE '%atelier%' OR LOWER(description) LIKE '%musicien%' OR LOWER(description) LIKE '%sono%'
    OR LOWER(description) LIKE '%spectacle%' OR LOWER(description) LIKE '%jeux%' OR LOWER(description) LIKE '%tombola%'
    OR LOWER(description) LIKE '%programme%' OR LOWER(description) LIKE '%concours%' OR LOWER(description) LIKE '%intervenant%'
    OR LOWER(description) LIKE '%bénévole%' OR LOWER(description) LIKE '%benevole%' OR LOWER(description) LIKE '%volontaire%'
    OR LOWER(description) LIKE '%déguis%' OR LOWER(description) LIKE '%chorale%' OR LOWER(description) LIKE '%danse%');

UPDATE planning_tasks SET category = 'Préparation'
WHERE category IS NULL AND (dayjtask IS NULL OR dayjtask = FALSE) AND description NOT LIKE '%JOUR J%' AND (
       LOWER(description) LIKE '%réserv%' OR LOWER(description) LIKE '%reserv%' OR LOWER(description) LIKE '%salle%'
    OR LOWER(description) LIKE '%montage%' OR LOWER(description) LIKE '%chauffage%' OR LOWER(description) LIKE '%matériel%'
    OR LOWER(description) LIKE '%materiel%' OR LOWER(description) LIKE '%prépar%' OR LOWER(description) LIKE '%prepar%'
    OR LOWER(description) LIKE '%install%' OR LOWER(description) LIKE '%ranger%' OR LOWER(description) LIKE '%rangement%'
    OR LOWER(description) LIKE '%nettoy%' OR LOWER(description) LIKE '%laver%' OR LOWER(description) LIKE '%torchon%'
    OR LOWER(description) LIKE '%récupér%' OR LOWER(description) LIKE '%recuper%' OR LOWER(description) LIKE '%clé%'
    OR LOWER(description) LIKE '%clef%' OR LOWER(description) LIKE '%lieu%' OR LOWER(description) LIKE '%imprim%'
    OR LOWER(description) LIKE '%impression%' OR LOWER(description) LIKE '%tables%' OR LOWER(description) LIKE '%chaises%'
    OR LOWER(description) LIKE '%vaisselle%' OR LOWER(description) LIKE '%décor%' OR LOWER(description) LIKE '%decor%'
    OR LOWER(description) LIKE '%mise en place%');
