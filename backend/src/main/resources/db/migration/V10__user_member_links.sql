-- Lien entre un compte Microsoft 365 et un nom de membre du planning (colonne « Responsable ») :
-- deviné automatiquement puis confirmé ou corrigé par l'utilisateur (« Je suis : … »).
-- member_name NULL : l'utilisateur a indiqué ne pas figurer dans la liste des membres.
CREATE TABLE user_member_links (
    username VARCHAR(255) PRIMARY KEY,
    member_name VARCHAR(255),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
