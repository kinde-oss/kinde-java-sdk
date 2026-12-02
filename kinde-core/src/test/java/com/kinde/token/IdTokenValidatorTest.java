package com.kinde.token;

import com.kinde.authorization.AuthorizationUrl;
import com.kinde.client.OidcMetaData;
import com.kinde.config.KindeConfig;
import com.kinde.exceptions.InvalidIdTokenException;
import com.kinde.session.KindeClientCodeSessionImpl;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.id.Issuer;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class IdTokenValidatorTest {

    private static final String ISSUER = "https://example.kinde.com";
    private static final Instant NOW = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static RSAKey key;

    @BeforeAll
    static void generateKey() throws Exception {
        key = new RSAKeyGenerator(2048).generate();
    }

    private static JWTClaimsSet.Builder claims() {
        return new JWTClaimsSet.Builder().subject("kp_1").issuer(ISSUER).audience("client")
                .expirationTime(Date.from(NOW.plusSeconds(600))).claim("nonce", "n-1");
    }

    private static String jwt(JWTClaimsSet.Builder claims) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private static void validate(JWTClaimsSet.Builder claims, String nonce) throws Exception {
        IdTokenValidator.validate(jwt(claims), ISSUER, "client", nonce, CLOCK);
    }

    private static void rejected(String reason, JWTClaimsSet.Builder claims) {
        InvalidIdTokenException e = assertThrows(InvalidIdTokenException.class, () -> validate(claims, "n-1"));
        assertTrue(e.getMessage().contains(reason), e.getMessage());
    }

    @Test
    @DisplayName("a token issued to this client for this login passes")
    void accepted() throws Exception {
        validate(claims(), "n-1");
        validate(claims().audience(java.util.List.of("other", "client")), "n-1");
        validate(claims().expirationTime(Date.from(NOW.minusSeconds(60))), "n-1");
    }

    @Test
    @DisplayName("a wrong issuer, audience, expiry or nonce is rejected")
    void rejectedTokens() {
        rejected("environment", claims().issuer("https://evil.example"));
        rejected("environment", claims().issuer(null));
        rejected("environment", claims().issuer(ISSUER + "/"));
        rejected("client", claims().audience("other"));
        rejected("client", claims().audience((String) null));
        rejected("expired", claims().expirationTime(Date.from(NOW.minusSeconds(61))));
        rejected("expired", claims().expirationTime(null));
        rejected("nonce", claims().claim("nonce", "n-2"));
        rejected("nonce", claims().claim("nonce", null));
        assertThrows(InvalidIdTokenException.class,
                () -> IdTokenValidator.validate("not-a-jwt", ISSUER, "client", "n-1", CLOCK));
        assertThrows(InvalidIdTokenException.class,
                () -> IdTokenValidator.validate(jwt(claims()), null, "client", "n-1", CLOCK));
    }

    @Test
    @DisplayName("an unknown nonce is not checked, everything else is")
    void unknownNonce() throws Exception {
        validate(claims().claim("nonce", "anything"), null);
        assertThrows(InvalidIdTokenException.class, () -> validate(claims().audience("other"), null));
    }

    @Test
    @DisplayName("the code exchange rejects an ID token from another login")
    void codeExchange() throws Exception {
        String body = "{\"access_token\":\"" + jwt(claims()) + "\",\"id_token\":\"" + jwt(claims())
                + "\",\"token_type\":\"bearer\",\"expires_in\":60}";
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            KindeConfig config = mock(KindeConfig.class);
            when(config.clientId()).thenReturn("client");
            when(config.clientSecret()).thenReturn("a-test-secret-that-is-long-enough");
            when(config.redirectUri()).thenReturn("http://localhost/callback");
            OIDCProviderMetadata metadata = mock(OIDCProviderMetadata.class);
            when(metadata.getIssuer()).thenReturn(new Issuer(ISSUER));
            when(metadata.getTokenEndpointURI()).thenReturn(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/token"));
            OidcMetaData meta = mock(OidcMetaData.class);
            when(meta.getOpMetadata()).thenReturn(metadata);

            URL url = new URL("http://localhost");
            AuthorizationUrl mine = new AuthorizationUrl(url, new CodeVerifier(), "s", null, null, 0L, "n-1");
            assertNotNull(new KindeClientCodeSessionImpl(config, meta, "code", mine).retrieveTokens().getIdToken());

            AuthorizationUrl other = new AuthorizationUrl(url, new CodeVerifier(), "s", null, null, 0L, "n-2");
            assertThrows(InvalidIdTokenException.class,
                    () -> new KindeClientCodeSessionImpl(config, meta, "code", other).retrieveTokens());
        } finally {
            server.stop(0);
        }
    }
}
