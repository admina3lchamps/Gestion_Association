package asso.gestion.accounting;

import java.time.DayOfWeek;
import java.time.LocalDate;

/**
 * Fréquence de l'export planifié de la comptabilité dans SharePoint ({@link WeeklyExportService}), choisie par les
 * administrateurs ({@code SettingsService.accountingExportFrequency}) : les jours où le passage de la nuit dépose un
 * classeur, le nombre de classeurs gardés et le délai sans dépôt au-delà duquel le rapport des administrateurs
 * avertit.
 */
public enum ExportFrequency {

    /** Chaque nuit ; un mois de classeurs gardé */
    DAILY(3),
    /** Le samedi : la fréquence d'origine, celle d'une installation où rien n'a été choisi */
    WEEKLY(8),
    /** Le 1er du mois */
    MONTHLY(32);

    /** Classeurs gardés au moins en quotidien : un mois */
    private static final int DAILY_KEEP = 30;

    private final int lateAfterDays;

    ExportFrequency(int lateAfterDays) {
        this.lateAfterDays = lateAfterDays;
    }

    /** Valeur du réglage → fréquence ; absente ou illisible (écrite à la main, autre version) : chaque semaine. */
    public static ExportFrequency of(String value) {
        for (ExportFrequency frequency : values()) {
            if (frequency.name().equals(value)) {
                return frequency;
            }
        }
        return WEEKLY;
    }

    /** Le passage de la nuit dépose un classeur ce jour-là (date de Paris). */
    public boolean due(LocalDate day) {
        return switch (this) {
            case DAILY -> true;
            case WEEKLY -> day.getDayOfWeek() == DayOfWeek.SATURDAY;
            case MONTHLY -> day.getDayOfMonth() == 1;
        };
    }

    /** Sans dépôt réussi depuis plus de ce nombre de jours — un passage manqué —, le rapport des administrateurs avertit. */
    public int lateAfterDays() {
        return lateAfterDays;
    }

    /**
     * Nombre de classeurs gardés dans le dossier.
     *
     * @param configured nombre réglé sur le serveur ({@code asso.backup.accounting-export-keep}, 12 par défaut : trois
     *                   mois d'exports hebdomadaires, un an d'exports mensuels)
     */
    public int keep(int configured) {
        return this == DAILY ? Math.max(configured, DAILY_KEEP) : configured;
    }
}
