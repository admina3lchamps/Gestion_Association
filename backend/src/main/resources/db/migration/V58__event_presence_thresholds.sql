-- Sans seuil propre, l'événement hérite des seuils globaux.
ALTER TABLE association_events ADD COLUMN presence_warn_pct INTEGER;
ALTER TABLE association_events ADD COLUMN presence_alert_pct INTEGER;

ALTER TABLE association_events ADD CONSTRAINT event_presence_thresholds_valid CHECK (
    (presence_warn_pct IS NULL AND presence_alert_pct IS NULL)
    OR (presence_warn_pct IS NOT NULL AND presence_alert_pct IS NOT NULL
        AND presence_alert_pct >= 0 AND presence_warn_pct <= 100
        AND presence_alert_pct <= presence_warn_pct)
);
