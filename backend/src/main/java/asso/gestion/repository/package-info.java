/**
 * Dépôts Spring Data JPA des entités de {@link asso.gestion.model}. Les requêtes sont déduites du nom des méthodes
 * (ex. {@code findBySeasonIdOrderByDisplayOrderAscIdAsc}). Les fonctions plus simples (À faire, CR, comptes…)
 * utilisent directement {@code JdbcTemplate} sans entité ni dépôt.
 */
package asso.gestion.repository;
