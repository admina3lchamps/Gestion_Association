package asso.gestion.festival;

import asso.gestion.security.CurrentUserService;
import asso.gestion.settings.SettingsService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Garde commune à toutes les routes de la fête ({@code /api/festival/**}) : l'espace est introuvable (404) tant qu'un
 * administrateur ne l'a pas ouvert aux membres ({@code SettingsService.festivalEnabled}), sauf pour les administrateurs,
 * qui le préparent avant l'ouverture. Comme pour la comptabilité, compte le profil affiché : en « Vue : Bureau » ou
 * « Vue : Membre », un administrateur voit ce que voient le bureau ou les membres.
 */
@Component
public class FestivalAccess {
    private final SettingsService settings;
    private final CurrentUserService currentUser;

    public FestivalAccess(SettingsService settings, CurrentUserService currentUser) {
        this.settings = settings;
        this.currentUser = currentUser;
    }

    public void requireOpen() {
        if (!settings.festivalEnabled() && !currentUser.current().admin()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }
}
