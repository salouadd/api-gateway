package com.neobank.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.neobank.gateway.security.SecurityConfig;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;

/**
 * Teste la règle de validation des JWT du contrat (§4) sans démarrer de serveur :
 * on fabrique de vrais tokens RS256 avec une paire de clés générée pour le test.
 */
class JwtValidationTests {

    private static final String ISSUER = "identity-service";
    private static final String AUDIENCE = "financial-coach-service";

    private static KeyPair identityKeys;   // clés "officielles" d'Identity dans ce test
    private static KeyPair attackerKeys;   // clés d'un attaquant qui forge ses propres tokens
    private static NimbusReactiveJwtDecoder decoder;
    private static HttpServer jwksServer;

    @BeforeAll
    static void preparer() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        identityKeys = generator.generateKeyPair();
        attackerKeys = generator.generateKeyPair();

        RSAPublicKey publicKey = (RSAPublicKey) identityKeys.getPublic();
        String jwks = "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"alg\":\"RS256\","
                + "\"kid\":\"identity-key\",\"n\":\"" + base64UrlUnsigned(publicKey.getModulus().toByteArray())
                + "\",\"e\":\"" + base64UrlUnsigned(publicKey.getPublicExponent().toByteArray()) + "\"}]}";
        jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwksServer.createContext("/jwks", exchange -> {
            byte[] body = jwks.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        jwksServer.start();

        decoder = NimbusReactiveJwtDecoder
                .withJwkSetUri("http://127.0.0.1:" + jwksServer.getAddress().getPort() + "/jwks")
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();
        decoder.setJwtValidator(SecurityConfig.jwtValidator(ISSUER, AUDIENCE));
    }

    @AfterAll
    static void stopJwksServer() {
        if (jwksServer != null) {
            jwksServer.stop(0);
        }
    }

    /** Fabrique un token signé RS256 avec la clé privée donnée. */
    private static String token(KeyPair signer, String issuer, Instant expiration) throws Exception {
        return token(signer, issuer, expiration, "identity-key");
    }

    private static String token(KeyPair signer, String issuer, Instant expiration, String keyId) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject("0b2f6a4e-1c1d-4f3e-9d57-8a3c1f2e9b10")
                .issuer(issuer)
                .audience(AUDIENCE)
                .issueTime(Date.from(Instant.now().minusSeconds(10)))
                .expirationTime(Date.from(expiration))
                .claim("role", "USER")
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(keyId).build(), claims);
        jwt.sign(new RSASSASigner(signer.getPrivate()));
        return jwt.serialize();
    }

    private static String base64UrlUnsigned(byte[] value) {
        int offset = value.length > 1 && value[0] == 0 ? 1 : 0;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(java.util.Arrays.copyOfRange(value, offset, value.length));
    }

    @Test
    void unTokenValideEstAccepte() throws Exception {
        String valide = token(identityKeys, ISSUER, Instant.now().plusSeconds(900));

        Jwt jwt = decoder.decode(valide).block();

        assertThat(jwt).isNotNull();
        assertThat(jwt.getSubject()).isEqualTo("0b2f6a4e-1c1d-4f3e-9d57-8a3c1f2e9b10");
        assertThat(jwt.<String>getClaim("role")).isEqualTo("USER");
    }

    @Test
    void unTokenExpireEstRefuse() throws Exception {
        // Expiré depuis 10 minutes : bien au-delà de la tolérance d'horloge de 60 s
        String expire = token(identityKeys, ISSUER, Instant.now().minusSeconds(600));

        assertThatThrownBy(() -> decoder.decode(expire).block()).isInstanceOf(JwtException.class);
    }

    @Test
    void unTokenSigneParUnAutreEstRefuse() throws Exception {
        // Token bien formé mais signé avec la clé de l'attaquant : la signature ne correspond pas
        String forge = token(attackerKeys, ISSUER, Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> decoder.decode(forge).block()).isInstanceOf(JwtException.class);
    }

    @Test
    void kidInconnuEstRefuse() throws Exception {
        String unknownKey = token(identityKeys, ISSUER, Instant.now().plusSeconds(900), "unknown-key");

        assertThatThrownBy(() -> decoder.decode(unknownKey).block()).isInstanceOf(JwtException.class);
    }

    @Test
    void algorithmeAutreQueRs256EstRefuse() throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject("user@example.invalid")
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .issueTime(Date.from(Instant.now().minusSeconds(10)))
                .expirationTime(Date.from(Instant.now().plusSeconds(900)))
                .claim("role", "USER")
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).keyID("identity-key").build(), claims);
        jwt.sign(new MACSigner(new byte[32]));

        assertThatThrownBy(() -> decoder.decode(jwt.serialize()).block()).isInstanceOf(JwtException.class);
    }

    @Test
    void unTokenDunMauvaisIssuerEstRefuse() throws Exception {
        String mauvaisIssuer = token(identityKeys, "autre-emetteur", Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> decoder.decode(mauvaisIssuer).block()).isInstanceOf(JwtException.class);
    }

    @Test
    void unTokenAvecUneMauvaiseAudienceEstRefuse() throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject("personne@example.invalid")
                .issuer(ISSUER)
                .audience("another-service")
                .issueTime(Date.from(Instant.now().minusSeconds(10)))
                .expirationTime(Date.from(Instant.now().plusSeconds(900)))
                .claim("role", "USER")
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        jwt.sign(new RSASSASigner(identityKeys.getPrivate()));

        assertThatThrownBy(() -> decoder.decode(jwt.serialize()).block()).isInstanceOf(JwtException.class);
    }

    @Test
    void unPayloadModifieApresSignatureEstRefuse() throws Exception {
        String valide = token(identityKeys, ISSUER, Instant.now().plusSeconds(900));
        String[] parts = valide.split("\\.");

        // L'attaquant remplace le role USER par ADMIN, mais ne peut pas refaire la signature
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replaceAll("\"role\"\\s*:\\s*\"USER\"", "\"role\":\"ADMIN\"");
        assertThat(payload).contains("ADMIN");   // garde-fou : la modification a bien eu lieu
        String escalade = parts[0] + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8))
                + "." + parts[2];

        assertThatThrownBy(() -> decoder.decode(escalade).block()).isInstanceOf(JwtException.class);
    }

    @Test
    void unTexteQuelconqueEstRefuse() {
        assertThatThrownBy(() -> decoder.decode("abc.def.ghi").block()).isInstanceOf(JwtException.class);
    }
}
