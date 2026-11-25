package asso.gestion.security;

import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.util.Base64URL;
import org.springframework.boot.ssl.pem.PemContent;
import org.springframework.security.oauth2.client.endpoint.AbstractOAuth2AuthorizationGrantRequest;
import org.springframework.security.oauth2.client.endpoint.NimbusJwtClientAuthenticationParametersConverter;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

/**
 * Certificat de l'inscription d'application Entra ID : la clé privée signe l'assertion client (JWT, RS256)
 * transmise à Microsoft lors de l'échange du code d'autorisation (méthode {@code private_key_jwt}),
 * à la place d'un secret client.
 * <p>
 * Valeur attendue : clé privée (PKCS#8 ou PKCS#1, non chiffrée) et certificat X.509 au format PEM,
 * directement ou encodés en Base64 (une seule ligne, plus simple à stocker dans une variable d'environnement).
 */
public final class EntraClientCertificate {

    private final X509Certificate certificate;
    private final RSAKey jwk;
    private final String sha1Thumbprint;

    private EntraClientCertificate(X509Certificate certificate, RSAKey jwk, String sha1Thumbprint) {
        this.certificate = certificate;
        this.jwk = jwk;
        this.sha1Thumbprint = sha1Thumbprint;
    }

    /**
     * Lit le certificat (PEM ou PEM encodé en Base64) ; une erreur explicite empêche le démarrage si la valeur est
     * absente ou invalide.
     */
    public static EntraClientCertificate load(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Certificat client Entra ID manquant : renseignez ORG_ENTRA_CLIENT_CERTIFICATE "
                    + "(clé privée + certificat PEM, éventuellement encodés en Base64), cf. scripts/azure/entra-app.sh");
        }
        String pem = PemContent.isPresentInText(value) ? value : decodeBase64(value);
        PemContent content = PemContent.of(pem);
        PrivateKey privateKey = content.getPrivateKey();
        List<X509Certificate> certificates = content.getCertificates();
        if (privateKey == null || certificates == null || certificates.isEmpty()) {
            throw new IllegalStateException("ORG_ENTRA_CLIENT_CERTIFICATE doit contenir la clé privée et le certificat au format PEM");
        }
        X509Certificate certificate = certificates.getFirst();
        if (!(privateKey instanceof RSAPrivateKey rsaPrivateKey) || !(certificate.getPublicKey() instanceof RSAPublicKey rsaPublicKey)) {
            throw new IllegalStateException("Le certificat client Entra ID doit utiliser une clé RSA (signature RS256)");
        }
        try {
            String sha1 = thumbprint(certificate, "SHA-1");
            RSAKey jwk = new RSAKey.Builder(rsaPublicKey)
                    .privateKey(rsaPrivateKey)
                    .keyUse(KeyUse.SIGNATURE)
                    .keyID(sha1)
                    .x509CertSHA256Thumbprint(new Base64URL(thumbprint(certificate, "SHA-256")))
                    .build();
            return new EntraClientCertificate(certificate, jwk, sha1);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Certificat client Entra ID illisible", e);
        }
    }

    /**
     * Convertisseur ajoutant {@code client_assertion_type} et {@code client_assertion} (JWT signé) aux requêtes
     * vers le point de terminaison de jeton, pour les inscriptions configurées en {@code private_key_jwt}.
     */
    public <T extends AbstractOAuth2AuthorizationGrantRequest> NimbusJwtClientAuthenticationParametersConverter<T> clientAssertionConverter() {
        NimbusJwtClientAuthenticationParametersConverter<T> converter =
                new NimbusJwtClientAuthenticationParametersConverter<>(registration -> jwk);
        // Entra ID identifie le certificat par son empreinte SHA-1 (en-tête x5t) ; x5t#S256 est ajouté à partir de la JWK
        converter.setJwtClientAssertionCustomizer(context -> context.getHeaders().x509SHA1Thumbprint(sha1Thumbprint));
        return converter;
    }

    public X509Certificate certificate() { return certificate; }

    /** Empreinte SHA-1 du certificat, encodée en Base64URL (valeur de l'en-tête x5t). */
    public String sha1Thumbprint() { return sha1Thumbprint; }

    public Instant notAfter() { return certificate.getNotAfter().toInstant(); }

    private static String decodeBase64(String value) {
        try {
            return new String(Base64.getMimeDecoder().decode(value.strip()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("ORG_ENTRA_CLIENT_CERTIFICATE n'est ni du PEM ni du PEM encodé en Base64", e);
        }
    }

    private static String thumbprint(X509Certificate certificate, String algorithm) throws GeneralSecurityException {
        byte[] digest = MessageDigest.getInstance(algorithm).digest(certificate.getEncoded());
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }
}
