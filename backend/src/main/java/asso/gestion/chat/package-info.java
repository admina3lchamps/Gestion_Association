/**
 * Messagerie instantanée interne (Échanges › Messagerie) : conversations à deux, groupes créés par les membres et fil
 * commun à tous les membres. Contenu chiffré en base (AES-256-GCM, {@link asso.gestion.crypto.PasswordCipher}), aucun
 * échange avec un service extérieur, absent de la sauvegarde ; l'Historique n'en garde qu'une mention quand un message est supprimé (qui, quand, genre de
 * conversation — jamais le contenu ni les participants), le message disparaissant des fils sans laisser de trace. Désactivable par les administrateurs
 * (réglage {@code chatEnabled}). Tables {@code chat_conversations}, {@code chat_members}, {@code chat_messages}.
 * Les liens internes reprennent les types des favoris, sans lire les favoris des personnes. Dans la pièce jointe
 * chiffrée : type de cible, identifiant et titre vérifié, jamais la fiche elle-même.
 */
package asso.gestion.chat;
