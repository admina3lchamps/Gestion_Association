/**
 * Entités JPA du planning : saisons, événements, tâches, membres, présences et entrées « Administratif ».
 * <p>
 * Le schéma de la base est créé et modifié uniquement par les migrations Flyway
 * ({@code src/main/resources/db/migration}) : ajouter un champ demande une nouvelle migration (ne jamais modifier
 * une migration existante). Certaines entités sont envoyées telles quelles en JSON à l'interface
 * ({@code AssociationEvent}, {@code Member}) : les noms des propriétés font partie de l'API.
 */
package asso.gestion.model;
