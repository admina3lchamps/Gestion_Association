package asso.gestion.settings;

import asso.gestion.accounting.AccountingService;
import asso.gestion.history.ChangeLogService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Paramètres généraux ({@link SettingsService}). Lecture : tous les membres de l'association. Modification : administrateurs
 * (voir SecurityConfig). Les réglages des menus (libellé, ordre, onglet changé de menu) laissent une mention dans
 * l'Historique. Le lien SharePoint n'est pas modifiable (configuration : asso.sharepoint-url) ; l'identité de
 * l'association ne l'est pas ici mais par ses propres routes ({@link OrganizationSettingsController}) : un champ
 * {@code organization} reçu par {@code PUT /api/settings} reste ignoré.
 */
@RestController
@RequestMapping("/api/settings")
public class SettingsController {

    /** Champs absents (null) = inchangés. */
    public record SettingsPayload(Integer membersWarnPct, Integer membersAlertPct, Integer fdfWarnPct, Integer fdfAlertPct,
                                  Boolean uiUserChoice, Boolean readOnlyMode,
                                  Boolean mailEnabled, String uiDensity, String uiCloseMode,
                                  Boolean adminReportEnabled, Integer uiFontScale,
                                  String uiDetailNav, Boolean uiDetailSwipe, List<String> navOrder,
                                  Boolean chatEnabled, Boolean chatPrivateEnabled, List<String> hiddenNav,
                                  List<String> navOrderMobile, List<String> hiddenNavMobile, BoardOrder boardOrder,
                                  String photosFolder, String photoLayout, String photoThumbsMobile, NavMask navMask,
                                  Boolean backupSharepointEnabled, NavLabel navLabel, NavMove navMove, NavReset navReset,
                                  Boolean accountingEnabled, Boolean accountingExportEnabled, String accountingExportFrequency,
                                  Boolean festivalEnabled, Integer signInRetentionMonths, Boolean signInAlertEnabled) {}

    /** Un onglet masqué ou réaffiché sur un appareil (« desktop » ou « mobile »). */
    public record NavMask(String device, String key, Boolean hidden) {}

    public record BoardOrder(String device, String key, Boolean first) {}

    /** Libellé d'un menu (« planning ») ou d'un onglet (« resources:stocks ») ; vide ou absent : libellé d'origine. */
    public record NavLabel(String key, String label) {}

    /**
     * Un menu ou un onglet déplacé sur un appareil : {@code menu} = menu d'arrivée d'un onglet, {@code before} =
     * élément devant lequel le placer (absent : à la fin).
     */
    public record NavMove(String device, String key, String menu, String before) {}

    /** Organisation d'origine des menus d'un appareil. */
    public record NavReset(String device) {}

    private final SettingsService settings;
    private final ChangeLogService changeLog;
    private final AccountingService accounting;

    public SettingsController(SettingsService settings, ChangeLogService changeLog, AccountingService accounting) {
        this.settings = settings;
        this.changeLog = changeLog;
        this.accounting = accounting;
    }

    @GetMapping
    public SettingsService.Settings get() {
        return settings.get();
    }

    /** Enregistre les valeurs présentes dans la requête (chaque groupe est validé séparément). */
    @PutMapping
    public SettingsService.Settings update(@RequestBody SettingsPayload payload) {
        // Sauvegarde d'une version précédente (ouverte au bureau, onglet masqué partout) : elle est fermée, pour de bon
        settings.settleAccounting();
        boolean accountingOpen = settings.accountingEnabled();
        if (payload.accountingEnabled() != null && payload.accountingEnabled() != accountingOpen) {
            // Ancien interrupteur « Comptabilité ouverte au bureau » (page restée ouverte d'avant sa suppression) : rien
            // n'est changé, et la réponse dit où cela se règle maintenant
            throw new IllegalArgumentException("Ce réglage a changé de place : pour ouvrir ou fermer la comptabilité au bureau, "
                    + "affichez ou masquez son onglet dans « Menus et onglets »");
        }
        NavMask mask = payload.navMask();
        if (!accountingOpen && mask != null && SettingsService.ACCOUNTING_TAB.equals(mask.key()) && Boolean.FALSE.equals(mask.hidden())) {
            // Afficher l'onglet de la comptabilité l'ouvre au bureau. Rien de la comptabilité ne s'enregistre en clair :
            // sans clé de chiffrement, elle ne s'ouvre pas
            accounting.requireKey();
        }
        try {
            // Réglages du smartphone d'abord : ceux de l'ordinateur, reçus dans la même demande, ne les remplacent pas
            if (payload.navOrderMobile() != null) {
                settings.updateNavOrderMobile(payload.navOrderMobile());
            }
            if (payload.hiddenNavMobile() != null) {
                settings.updateHiddenNavMobile(payload.hiddenNavMobile());
            }
            if (payload.navOrder() != null) {
                settings.updateNavOrder(payload.navOrder());
            }
            if (payload.hiddenNav() != null) {
                settings.updateHiddenNav(payload.hiddenNav());
            }
            if (mask != null) {
                settings.updateNavMask(mask.device(), mask.key(), mask.hidden());
            }
        } finally {
            // Même si la suite de la demande est refusée : ce qui en a été enregistré a pu fermer la comptabilité
            accountingOpenedOrClosed(accountingOpen);
        }
        // Menus : un changement à la fois, appliqué à ce qui est enregistré, et mentionné dans l'Historique
        if (payload.boardOrder() != null) {
            BoardOrder order = payload.boardOrder();
            logged(settings.updateBoardOrder(order.device(), order.key(), order.first()));
        }
        if (payload.navReset() != null) {
            logged(settings.resetNavLayout(payload.navReset().device()));
        }
        if (payload.navMove() != null) {
            NavMove move = payload.navMove();
            logged(settings.updateNavMove(move.device(), move.key(), move.menu(), move.before()));
        }
        if (payload.navLabel() != null) {
            logged(settings.updateNavLabel(payload.navLabel().key(), payload.navLabel().label()));
        }
        settings.updateAppearance(payload.uiUserChoice(),
                payload.uiDensity(), payload.uiCloseMode(), payload.uiFontScale(), payload.uiDetailNav(),
                payload.uiDetailSwipe());
        if (payload.chatEnabled() != null) {
            settings.updateChatEnabled(payload.chatEnabled());
        }
        if (payload.photosFolder() != null) {
            settings.updatePhotosFolder(payload.photosFolder());
        }
        settings.updatePhotoDisplay(payload.photoLayout(), payload.photoThumbsMobile());
        if (payload.chatPrivateEnabled() != null) {
            settings.updateChatPrivateEnabled(payload.chatPrivateEnabled());
        }
        if (payload.backupSharepointEnabled() != null) {
            settings.updateBackupSharepointEnabled(payload.backupSharepointEnabled());
        }
        if (payload.accountingExportEnabled() != null) {
            settings.updateAccountingExportEnabled(payload.accountingExportEnabled());
        }
        if (payload.accountingExportFrequency() != null) {
            settings.updateAccountingExportFrequency(payload.accountingExportFrequency());
        }
        if (payload.signInRetentionMonths() != null || payload.signInAlertEnabled() != null) {
            settings.updateSignInFailures(payload.signInRetentionMonths(), payload.signInAlertEnabled());
        }
        if (payload.festivalEnabled() != null && payload.festivalEnabled() != settings.festivalEnabled()) {
            settings.updateFestivalEnabled(payload.festivalEnabled());
            changeLog.note(payload.festivalEnabled() ? "Espace fête ouvert aux membres" : "Espace fête fermé");
        }
        settings.updateFlags(payload.readOnlyMode(), payload.mailEnabled(), payload.adminReportEnabled());
        return settings.update(payload.membersWarnPct(), payload.membersAlertPct(), payload.fdfWarnPct(), payload.fdfAlertPct());
    }

    /**
     * Comptabilité ouverte ou fermée au bureau par l'affichage de son onglet (masqué sur ordinateur et sur smartphone :
     * fermée). Données confidentielles : qui l'a fait reste dans l'Historique. Ouverte alors qu'elle est entièrement
     * vide, elle reçoit ses comptes et natures de départ ; fermée, elle reste entière pour les administrateurs.
     */
    private void accountingOpenedOrClosed(boolean wasOpen) {
        settings.settleAccounting();
        boolean open = settings.accountingEnabled();
        if (open == wasOpen) {
            return;
        }
        if (open) {
            accounting.ensureDefaults(null);
        }
        changeLog.note(open ? "Comptabilité ouverte au bureau" : "Comptabilité fermée au bureau");
    }

    /** Mention dans l'Historique d'un réglage des menus (les réglages ne sont pas des lignes suivies : rien à annuler). */
    private void logged(String sentence) {
        if (sentence != null) {
            changeLog.note(sentence);
        }
    }
}
