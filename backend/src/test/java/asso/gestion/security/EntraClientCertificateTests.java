package asso.gestion.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponse;
import org.springframework.util.MultiValueMap;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Lecture du certificat client Entra ID (PEM ou Base64) et assertion client signée. */
class EntraClientCertificateTests {

    private static final String TOKEN_URI = "https://login.microsoftonline.com/tenant/oauth2/v2.0/token";

    private static String testPem() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-test.yml"));
        return yaml.getObject().getProperty("asso.security.client-certificate");
    }

    @Test
    void loadsPemDirectlyOrEncodedInBase64() throws Exception {
        String pem = testPem();
        EntraClientCertificate fromPem = EntraClientCertificate.load(pem);
        EntraClientCertificate fromBase64 = EntraClientCertificate.load(
                Base64.getEncoder().encodeToString(pem.getBytes(StandardCharsets.UTF_8)));

        String expectedX5t = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-1").digest(fromPem.certificate().getEncoded()));
        assertThat(fromPem.sha1Thumbprint()).isEqualTo(expectedX5t);
        assertThat(fromBase64.sha1Thumbprint()).isEqualTo(expectedX5t);
    }

    @Test
    void rejectsMissingOrInvalidCertificate() {
        assertThatThrownBy(() -> EntraClientCertificate.load(""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ORG_ENTRA_CLIENT_CERTIFICATE");
        assertThatThrownBy(() -> EntraClientCertificate.load("pas un certificat !"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void signsClientAssertionExpectedByEntraId() throws Exception {
        EntraClientCertificate certificate = EntraClientCertificate.load(testPem());
        ClientRegistration registration = ClientRegistration.withRegistrationId("azure")
                .clientId("client-id")
                .clientAuthenticationMethod(ClientAuthenticationMethod.PRIVATE_KEY_JWT)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("https://app.example/login/oauth2/code/azure")
                .authorizationUri("https://login.microsoftonline.com/tenant/oauth2/v2.0/authorize")
                .tokenUri(TOKEN_URI)
                .build();
        OAuth2AuthorizationRequest request = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri(registration.getProviderDetails().getAuthorizationUri())
                .clientId("client-id").redirectUri(registration.getRedirectUri()).state("state").build();
        OAuth2AuthorizationResponse response = OAuth2AuthorizationResponse.success("code")
                .redirectUri(registration.getRedirectUri()).state("state").build();

        MultiValueMap<String, String> parameters = certificate.<OAuth2AuthorizationCodeGrantRequest>clientAssertionConverter()
                .convert(new OAuth2AuthorizationCodeGrantRequest(registration, new OAuth2AuthorizationExchange(request, response)));

        assertThat(parameters.getFirst("client_assertion_type"))
                .isEqualTo("urn:ietf:params:oauth:client-assertion-type:jwt-bearer");
        SignedJWT assertion = SignedJWT.parse(parameters.getFirst("client_assertion"));
        assertThat(assertion.verify(new RSASSAVerifier((RSAPublicKey) certificate.certificate().getPublicKey()))).isTrue();
        assertThat(assertion.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
        assertThat(assertion.getHeader().getX509CertThumbprint()).hasToString(certificate.sha1Thumbprint());
        assertThat(assertion.getJWTClaimsSet().getIssuer()).isEqualTo("client-id");
        assertThat(assertion.getJWTClaimsSet().getSubject()).isEqualTo("client-id");
        assertThat(assertion.getJWTClaimsSet().getAudience()).containsExactly(TOKEN_URI);
        assertThat(assertion.getJWTClaimsSet().getJWTID()).isNotBlank();
        assertThat(assertion.getJWTClaimsSet().getExpirationTime()).isInTheFuture();
    }
}
