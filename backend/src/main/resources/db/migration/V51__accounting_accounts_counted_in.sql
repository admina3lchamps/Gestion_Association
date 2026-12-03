-- Comptabilité : compte « compté dans » un autre compte de la même comptabilité — un compte virtuel, part d'un vrai
-- compte (la section qui n'a pas de compte en banque à elle : son argent est sur le compte courant de l'association).
-- Tout ce qui se passe sur ce compte compte aussi dans le solde du compte désigné, sauf son solde de départ ; lui garde
-- sa propre vue, hors du total des comptes. Sans valeur : un compte ordinaire.
-- Pas de clé étrangère : la référence est vérifiée par l'application à l'écriture, et une valeur qui ne désigne plus un
-- compte de la même comptabilité est ignorée à la lecture. La version précédente de l'application ignore la colonne.
ALTER TABLE accounting_accounts ADD COLUMN counted_in_id BIGINT;
