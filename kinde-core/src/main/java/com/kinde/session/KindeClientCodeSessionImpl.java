package com.kinde.session;

import com.google.inject.Inject;
import com.kinde.authorization.AuthorizationUrl;
import com.kinde.client.OidcMetaData;
import com.kinde.config.KindeConfig;
import com.kinde.entitlements.KindeEntitlements;
import com.kinde.guice.KindeAnnotations;
import com.kinde.token.AccessToken;
import com.kinde.token.IDToken;
import com.kinde.token.IdTokenValidator;
import com.kinde.token.KindeTokens;
import com.kinde.token.RefreshToken;
import com.kinde.user.UserInfo;
import com.nimbusds.oauth2.sdk.*;
import com.nimbusds.oauth2.sdk.auth.ClientAuthentication;
import com.nimbusds.oauth2.sdk.auth.ClientSecretBasic;
import com.nimbusds.oauth2.sdk.auth.Secret;
import com.nimbusds.oauth2.sdk.http.HTTPRequest;
import com.nimbusds.oauth2.sdk.http.HTTPResponse;
import com.nimbusds.oauth2.sdk.id.ClientID;
import com.nimbusds.oauth2.sdk.id.Issuer;
import com.nimbusds.oauth2.sdk.token.BearerAccessToken;
import com.nimbusds.openid.connect.sdk.UserInfoRequest;
import com.nimbusds.openid.connect.sdk.UserInfoResponse;
import lombok.SneakyThrows;

import org.checkerframework.checker.nullness.qual.Nullable;
import java.net.URI;
import java.time.Clock;

/**
 * Implementation of KindeClientSession for authorization code-based sessions.
 * This implementation extends KindeClientSessionImpl and inherits entitlements functionality
 * through Guice dependency injection.
 */
public class KindeClientCodeSessionImpl extends KindeClientSessionImpl {

    private final String code;
    private final AuthorizationUrl authorizationUrl;
    private AccessToken accessToken;
    private KindeTokens cachedTokens;

    @Inject
    public KindeClientCodeSessionImpl(
            KindeConfig kindeConfig,
            OidcMetaData oidcMetaData,
            @KindeAnnotations.KindeCode String code,
            @KindeAnnotations.AuthorizationUrl @Nullable AuthorizationUrl authorizationUrl) {
        super(kindeConfig, oidcMetaData);
        this.code = code;
        this.authorizationUrl = authorizationUrl;
    }

    /**
     * Sets the entitlements instance. This method is called by Guice after construction
     * to inject the KindeEntitlements dependency.
     * 
     * @param entitlements The KindeEntitlements instance to inject
     */
    @Inject
    public void setEntitlements(KindeEntitlements entitlements) {
        super.setEntitlements(entitlements);
    }

    @Override
    @SneakyThrows
    public KindeTokens retrieveTokens() {
        if (this.cachedTokens != null) {
            return this.cachedTokens;
        }

        AuthorizationCode code = new AuthorizationCode(this.code);
        URI callback = new URI(this.kindeConfig.redirectUri());
        AuthorizationGrant codeGrant = this.authorizationUrl == null ? new AuthorizationCodeGrant(code, callback) :
                new AuthorizationCodeGrant(code, callback, this.authorizationUrl.getCodeVerifier());

        ClientID clientID = new ClientID(this.kindeConfig.clientId());
        Secret clientSecret = new Secret(this.kindeConfig.clientSecret());
        ClientAuthentication clientAuth = new ClientSecretBasic(clientID, clientSecret);
        URI tokenEndpoint = this.oidcMetaData.getOpMetadata().getTokenEndpointURI();

        TokenRequest request = new TokenRequest(tokenEndpoint, clientAuth, codeGrant);
        HTTPRequest httpRequest = request.toHTTPRequest();
        httpRequest.setHeader("Kinde-SDK", "Java/2.0.1");

        HTTPResponse httpResponse = httpRequest.send();
        TokenResponse response = TokenResponse.parse(httpResponse);

        if (!response.indicatesSuccess()) {
            TokenErrorResponse errorResponse = response.toErrorResponse();
            String errorDetail = errorResponse.getErrorObject() != null
                    ? errorResponse.getErrorObject().getCode() + ": " + errorResponse.getErrorObject().getDescription()
                    : errorResponse.toString();
            throw new Exception("Token exchange failed - " + errorDetail
                    + " | Raw response: " + httpResponse.getContent());
        }
        AccessTokenResponse successResponse = response.toSuccessResponse();

        String idTokenStr = (String) successResponse.getCustomParameters().get("id_token");

        IDToken idToken = null;
        if (idTokenStr != null) {
            // Its claims decide who signed in and how, so it must belong to this login
            Issuer issuer = this.oidcMetaData.getOpMetadata().getIssuer();
            IdTokenValidator.validate(idTokenStr, issuer == null ? null : issuer.getValue(),
                    this.kindeConfig.clientId(),
                    this.authorizationUrl == null ? null : this.authorizationUrl.getNonce(),
                    Clock.systemUTC());
            idToken = IDToken.init(idTokenStr, true);
        }

        this.accessToken = com.kinde.token.AccessToken.init(successResponse.getTokens().getAccessToken().getValue(), true);

        RefreshToken refreshToken = null;
        if (successResponse.getTokens().getRefreshToken() != null) {
            refreshToken = com.kinde.token.RefreshToken.init(successResponse.getTokens().getRefreshToken().getValue(), true);
        }

        this.cachedTokens = new KindeTokens(this.kindeConfig.scopes(), idToken, this.accessToken, refreshToken);
        return this.cachedTokens;
    }

    @Override
    @SneakyThrows
    public UserInfo retrieveUserInfo() {
        if (this.accessToken == null) {
            retrieveTokens();
        }
        BearerAccessToken token = new BearerAccessToken(this.accessToken.token());

        HTTPResponse httpResponse = new UserInfoRequest(this.oidcMetaData.getOpMetadata().getUserInfoEndpointURI(), token)
                .toHTTPRequest()
                .send();

        UserInfoResponse userInfoResponse = UserInfoResponse.parse(httpResponse);

        if (!userInfoResponse.indicatesSuccess()) {
            throw new Exception(userInfoResponse.toErrorResponse().toString());
        }

        return new UserInfo(userInfoResponse.toSuccessResponse().getUserInfo());
    }
}
