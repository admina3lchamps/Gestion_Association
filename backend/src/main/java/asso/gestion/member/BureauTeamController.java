package asso.gestion.member;

import asso.gestion.member.MemberAdminService.BureauMember;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Espace bureau › Suivi, bloc « Bureau » : les membres du bureau de la saison demandée — nom, fonction, personne —,
 * sans aucune donnée de compte. Lecture par le bureau (règle de SecurityConfig) ; la composition se règle dans
 * {@link MemberAdminController} (administrateurs).
 */
@RestController
@RequestMapping("/api/members")
public class BureauTeamController {

    private final MemberAdminService members;

    public BureauTeamController(MemberAdminService members) {
        this.members = members;
    }

    /** Membres du bureau de la saison demandée ({@code seasonId} absent : celle d'aujourd'hui), ordre de la liste. */
    @GetMapping("/bureau")
    public List<BureauMember> bureau(@RequestParam(required = false) Long seasonId) {
        return members.bureauTeam(seasonId);
    }
}
