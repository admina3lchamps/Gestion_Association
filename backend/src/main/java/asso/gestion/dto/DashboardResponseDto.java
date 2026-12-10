package asso.gestion.dto;

import asso.gestion.admin.AdminEntryDto;
import asso.gestion.model.AssociationEvent;
import asso.gestion.service.SeasonService;

import java.util.List;

/**
 * Toutes les données d'une saison, envoyées en une seule réponse à l'interface ({@code GET /api/dashboard}).
 * Construit par {@code PlanningService#getFullDashboard}. Les noms des composants sont les noms des champs JSON.
 *
 * @param events      tous les événements de la saison, même ceux sans suivi des présences
 * @param adminAccounts entrées de l'onglet « Administratif » (communes à toutes les saisons)
 */
public record DashboardResponseDto(
    SeasonService.SeasonDto season,
    List<AssociationEvent> events,
    List<PlanningTaskDto> tasks,
    MemberMatrixDto memberMatrix,
    List<AdminEntryDto> adminAccounts
) {}
