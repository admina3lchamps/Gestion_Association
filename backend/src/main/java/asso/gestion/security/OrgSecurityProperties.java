package asso.gestion.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Réglages de sécurité ({@code asso.security.*} dans application.yml ou variables d'environnement) : tenant et domaine,
 * groupes Microsoft 365 donnant les rôles MEMBRE et BUREAU, administrateurs et certificat de l'application Entra ID.
 * Tenant, domaine, groupes et administrateurs sont propres à chaque installation : aucune valeur par défaut, le
 * démarrage les exige ({@code config.RequiredSettings}).
 */
@ConfigurationProperties(prefix = "asso.security")
public class OrgSecurityProperties {

    /** Identifiant (GUID) du tenant Microsoft 365 : adresse de l'émetteur des jetons (application.yml). */
    private String tenantId = "";
    /** Domaine du tenant Microsoft 365, transmis à Microsoft (domain_hint) pour une connexion directe. */
    private String tenantDomain = "";

    /** Adresse mail du groupe Microsoft 365 autorisé à accéder à l'application. */
    private String membersGroup = "";

    /** Adresse mail du groupe Microsoft 365 autorisé à modifier Événements, Administratif, Membres et messages. */
    private String bureauGroup = "";

    /**
     * Administrateurs : identifiant de connexion (UPN) ou adresse d'un groupe Microsoft 365.
     * Ils peuvent préparer la saison suivante, consulter l'historique et changer de profil de visualisation.
     */
    private List<String> admins = new ArrayList<>();

    /**
     * Certificat de l'inscription d'application Entra ID (clé privée + certificat PEM, éventuellement encodés en Base64),
     * utilisé pour signer l'assertion client à la place d'un secret.
     */
    private String clientCertificate;

    /**
     * Durée maximale d'une session, en heures (0 : sans limite). Les rôles ne sont lus qu'à la connexion, et l'interface
     * interroge le serveur en permanence : sans cette limite, une session ne se terminerait jamais et un rôle retiré dans
     * Microsoft 365 resterait actif. Passé ce délai, l'application repasse par Microsoft, qui relit les groupes.
     */
    private int sessionMaxHours = 24;

    public int getSessionMaxHours() { return sessionMaxHours; }
    public void setSessionMaxHours(int sessionMaxHours) { this.sessionMaxHours = sessionMaxHours; }

    public String getClientCertificate() { return clientCertificate; }
    public void setClientCertificate(String clientCertificate) { this.clientCertificate = clientCertificate; }

    public List<String> getAdmins() { return admins; }
    public void setAdmins(List<String> admins) { this.admins = admins; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }
    public String getTenantDomain() { return tenantDomain; }
    public void setTenantDomain(String tenantDomain) { this.tenantDomain = tenantDomain; }

    public String getMembersGroup() { return membersGroup; }
    public void setMembersGroup(String membersGroup) { this.membersGroup = membersGroup; }

    public String getBureauGroup() { return bureauGroup; }
    public void setBureauGroup(String bureauGroup) { this.bureauGroup = bureauGroup; }
}
