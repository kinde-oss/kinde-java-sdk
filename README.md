# Kinde Java SDK

The Kinde SDK for Java.

[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg?style=flat-square)](https://makeapullrequest.com) [![Kinde Docs](https://img.shields.io/badge/Kinde-Docs-eee?style=flat-square)](https://kinde.com/docs/developer-tools) [![Kinde Community](https://img.shields.io/badge/Kinde-Community-eee?style=flat-square)](https://thekindecommunity.slack.com)

## Development

This project contains an SDK package with a class called KindClientSDK. Inside this class, you will find all the main functions and methods that you need to use in another project. Any changes related to the SDK should be made through this file.

Additionally, within the SDK package, there is a callback controller class where we have implemented a method for handling callback requests. If you need to make any changes to the callback request processing, you should do so in this file.

Furthermore, the SDK package includes sub-packages for enums, OAuth2, storage, and utilities. In the storage package, you will find functionality related to cookie storage, and within the OAuth2 package, we have classes for handling authorization code, client credentials, and PKCE (Proof Key for Code Exchange).

These components collectively make up the SDK, and you should make any necessary modifications or enhancements within the respective files to maintain and extend the SDK's functionality.

### Project Dependencies

#### Maven

To use this SDK, include the following POM dependency.

```xml
    <dependency>
      <groupId>com.kinde</groupId>
      <artifactId>kinde-core</artifactId>
      <version>3.0.1</version>
    </dependency>
```

#### Gradle

To use the SDK with a Gradle build process, please use the following dependency.

```groovy
    configuration('com.kinde:kinde-core:3.0.1')
```

### Building the SDK from Source

1. Clone the repository to your machine:

   ```bash
   git clone https://github.com/kinde-oss/kinde-java-sdk
   ```

2. Go into the project:

   ```bash
   cd kinde-java-sdk
   ```

3. Install the dependencies:

   ```bash
   mvn -B clean package
   ```

## Documentation

For details on integrating this SDK into your project, head over to the [Kinde docs](https://kinde.com/docs/) and see the [Java SDK](<[link-to-kinde-doc](https://kinde.com/docs/developer-tools/)>) doc 👍🏼.

Maven will automatically download the dependency from your local repository and make it available in your project.

## Kinde Agent Authentication (CIMD, DCR, and MCP)

The Java SDK supports Kinde-protected resource servers and OAuth agent clients. CIMD
(Client ID Metadata Document) is preferred: publish the document at the HTTPS URL used
as the client ID. Dynamic Client Registration (DCR) is used when CIMD is unavailable.
Neither flow requests the `openid` scope.

### Resource server core

Add `com.kinde:kinde-core` and configure the application domain, application client
credentials, and the exact HTTPS resource URL:

```java
KindeAgentAuthOptions options = KindeAgentAuthOptions.builder()
        .domain("https://<your-kinde-domain>")
        .applicationClientId("<application-client-id>")
        .applicationClientSecret("<application-client-secret>")
        .resourceUrl("https://api.example.com/mcp")
        .scopesSupported(List.of("tools:read", "tools:write"))
        .build();

KindeAgentAuth auth = new KindeAgentAuth(options, HttpClient.newHttpClient());
KindeAgentAuthContext context = auth.verifyAuthorizationHeader(
        request.getHeader("Authorization"));
```

The default verifier introspects every token using the scoped agent endpoint and
application credentials. This adds a network round trip to each protected request and
makes Kinde availability part of the request path. Introspection is not cached so token
revocation takes effect on the next request. The SDK also exposes RFC 9728
protected-resource metadata and bearer challenges. Protect the MCP resource URL and
publish its metadata at
`/.well-known/oauth-protected-resource` with the resource path appended (for example,
`/.well-known/oauth-protected-resource/mcp`).

### Spring Boot resource server

Set `kinde.agent-auth.enabled=true` and configure these properties (use environment
variables or a secret manager for the secret):

```yaml
kinde:
  agent-auth:
    enabled: true
    domain: https://<your-kinde-domain>
    application-client-id: ${KINDE_APPLICATION_CLIENT_ID}
    application-client-secret: ${KINDE_APPLICATION_CLIENT_SECRET}
    resource-url: https://api.example.com/mcp
    verification: introspection
    scopes-supported: [tools:read, tools:write]
```

The starter exposes `KindeAgentAuthFilter` as a bean but does not register it globally.
Add it to the security chain that protects the MCP resource:

```java
http.securityMatcher("/mcp/**")
        .csrf(csrf -> csrf.disable()) // Only for this bearer-only chain, not cookie-authenticated routes.
        .addFilterBefore(kindeAgentAuthFilter, AuthorizationFilter.class)
        .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated());
```

Add a separate, higher-priority security chain for
`/.well-known/oauth-protected-resource` and its resource-path descendants with
`permitAll()`, before any catch-all OAuth login chain, so discovery is anonymous.

The filter stores `KindeAgentAuthContext` on the request and creates Spring authorities
named `SCOPE_<scope>` and `PERMISSION_<permission>`. For optional local JWT validation,
set `verification: jwt` and provide the application's existing `JwtDecoder`. Configure
that decoder with the Kinde domain as `iss` (not
`/oauth2/agents/{applicationClientId}`); the SDK additionally checks RS256, the exact
resource URL in `aud`, and token expiry. Introspection remains the default because a
locally validated JWT stays accepted until it expires, even after the user revokes it.
The decoder auto-configured from `kinde.oauth2.domain` already uses the bare domain as
its issuer. Spring Boot binds both `KINDE_AGENTAUTH_VERIFICATION` and
`KINDE_AGENT_AUTH_VERIFICATION` to `kinde.agent-auth.verification`.
If the resource is called cross-origin, configure the application's CORS layer before
the auth filter, allow the required MCP methods/headers, and expose `WWW-Authenticate`.
The auth filter passes `OPTIONS` preflight requests through without requiring a token.

For a non-root servlet context, include the public context prefix in `resource-url`.
Route the advertised origin-level metadata URL through your ingress. For example, with
`server.servlet.context-path=/app` and resource URL `https://api.example.com/app/mcp`,
rewrite `/.well-known/oauth-protected-resource/app/mcp` to
`/app/.well-known/oauth-protected-resource/app/mcp` before forwarding to Spring. Keep
the public well-known URL unchanged in the challenge.

### Agent client core

Add `com.kinde:kinde-core`. The client discovers protected-resource and authorization
server metadata, prefers a supported CIMD URL, otherwise performs DCR, and uses PKCE
S256. For CIMD, publish a valid document at `clientMetadataUrl`; its HTTPS redirect URI
must use the same host. For DCR, omit `clientMetadataUrl` and provide a redirect URI.
When using a pre-registered client secret, also set `trustedIssuer` to the exact
authorization-server issuer. A different discovered issuer is rejected.

```java
KindeAgentClient client = new KindeAgentClient(
        KindeAgentClientOptions.builder()
                .resourceUrl("https://api.example.com/mcp")
                .clientMetadataUrl("https://agent.example.com/oauth/client.json")
                .redirectUri("https://agent.example.com/oauth/callback")
                .scopes(List.of("tools:read"))
                .build(),
        HttpClient.newHttpClient(),
        agentStore);

KindeAgentAuthorizationRequest authorization = client.beginAuthorization();
// Redirect the user-agent to authorization.authorizationUrl().
// In the registered HTTPS callback:
KindeAgentToken token = client.completeAuthorization(code, state, issuer);
```

`KindeClientMetadataDocument.build(...)` creates the CIMD JSON. Implement `KindeAgentStore`
with encrypted, durable storage for production; the in-memory store is intended only for
development and tests. Implement `withRefreshLock` per issuer and resource; stores shared
across processes or instances must use a distributed lock. Disconnect generations must
also be shared and persistent for each issuer and resource, including when no token exists.
Custom stores must implement `getDisconnectGeneration` and `advanceDisconnectGeneration`.
They must also coordinate `withRegistrationLock` and persistent registration generations
per issuer and redirect URI across instances. When both locks are needed, acquire the
registration lock before the refresh lock.

Pending OAuth state and PKCE verifiers are held by the `KindeAgentClient` instance, not in
`KindeAgentStore`. In a multi-instance deployment, ensure the callback is routed to the
same instance that started authorization (for example, with instance-affine session
routing). A shared durable store alone does not provide this callback affinity. A disconnect
invalidates pending callbacks for the same issuer and resource across instances.

Discovery can follow a resource's metadata hint and advertised authorization server to
other HTTPS origins before validating their metadata. When connecting to third-party
resources, independently restrict outbound network access to trusted destinations,
including private services; `trustedIssuer` protects configured secrets, not discovery egress.

Call the resource through the client so the bearer token is attached, refreshed when it
is about to expire, and refreshed once more if the resource answers `401`. Tokens are
only sent to `resourceUrl` (or paths below it):
The supplied `HttpClient` must have automatic redirects disabled for introspection,
`fetch`, and OAuth form requests.

```java
try {
    HttpResponse<String> response = client.fetch(
            HttpRequest.newBuilder(URI.create("https://api.example.com/mcp/tools")).build(),
            HttpResponse.BodyHandlers.ofString());
} catch (KindeAgentAuthorizationRequiredException exception) {
    // Sign-in is needed again, or the resource returned 403 insufficient_scope:
    KindeAgentAuthorizationRequest stepUp = client.beginAuthorization(exception.getRequiredScopes());
}
```

`client.disconnect()` removes the stored token and revokes the refresh token; if
revocation fails, call `client.retryPendingRevocations()` on the same client instance.
This retry does not remove a connection established after the failed disconnect.
`client.disconnect(true)` also forgets a dynamically registered client.

Spring Boot can serve the CIMD document when `kinde.agent-auth.client-metadata-url` is
set, even when resource-server authentication is disabled. Set `client-metadata-path`
to the application-relative path (excluding the servlet context and DispatcherServlet prefixes), and provide
`client-metadata-name` and `redirect-uris`; the generated document is served at that
path. A `KindeAgentClient` bean also enables the OAuth callback controller, configurable
with `kinde.agent-client.callback-path`.

### Official Java MCP SDK adapter

Add `com.kinde:kinde-mcp` alongside the official Java MCP SDK. Run the Kinde filter before
the MCP servlet transport, then pass the adapter's extractor to the transport. The
extractor makes the authenticated context available to MCP tool filters:

```java
var transport = HttpServletStreamableServerTransportProvider.builder()
        .mcpEndpoint("/mcp")
        .contextExtractor(KindeMcpAuth.contextExtractor())
        .build();

McpServer.sync(transport)
        .addToolFilter((context, tool) ->
                KindeMcpAuth.hasPermission(context, tool.name()))
        .build();
```

The adapter expects the request to have been authenticated by `KindeAgentAuthFilter`;
it does not authenticate tokens itself.

On the MCP client side, `KindeMcpClientAuth` adds the agent's token to the official
transport and refreshes it once when the server answers `401`. Sign the user in with
`KindeAgentClient.beginAuthorization()` before connecting:

```java
KindeMcpClientAuth auth = new KindeMcpClientAuth(agentClient);
var transport = HttpClientStreamableHttpTransport.builder("https://api.example.com")
        .endpoint("/mcp")
        .httpRequestCustomizer(auth)
        .authorizationErrorHandler(auth.authorizationErrorHandler())
        .build();
```

On `403 insufficient_scope`, the adapter surfaces an `UncheckedIOException` whose
cause is `KindeAgentAuthorizationRequiredException`. Pass the cause's required scopes
to `beginAuthorization(scopes)` to start step-up.

### J2EE

The `kinde-j2ee` module provides a servlet filter and servlets for protected-resource
metadata, CIMD metadata, and the authorization callback. Configure the auth filter with
`domain`, `applicationClientId`, `applicationClientSecret`, and `resourceUrl` init
parameters, and map it before the protected resource servlet. See
[`kinde-j2ee/README.md`](./kinde-j2ee/README.md) for a `web.xml` example.

### Library Usage

#### Set up the following environment variables

The following basic environmental variables are required at a minimum for connecting to Kinde. This will enable the development of an M2M client service.

```shell
export KINDE_DOMAIN=https://<replace>.kinde.com # This is the domain you setup at kinde
export KINDE_CLIENT_ID=<replace> # the id for the client connecting to Kinde
export KINDE_CLIENT_SECRET=<replace> # the secret used to authenticate the client against Kinde
```

If a user login is to be validated against Kinde, a redirect uri must be provided. 

```shell
export KINDE_REDIRECT_URI=http://localhost:8080/kinde-j2ee-app/login
```

The redirect URI/URL used post successfull login. It is the URL that the PKCE client CODE will be set to. A query parameter of ?code='value' must be processed

#### Setup .env environmental files.

The Kinde library supports .env files. They must be located in the directory from which the application is executed.

```shell
KINDE_DOMAIN=https://<replace>.kinde.com
KINDE_CLIENT_ID=<replace>
KINDE_CLIENT_SECRET=<replace>
KINDE_REDIRECT_URI=http://localhost:8080/kinde-j2ee-app/login
```

#### Server Example

To make an M2M server token request onto Kinde, first set up the appropriate environmental variables

##### By shell export

Run these exports before running your service.

```shell
export KINDE_DOMAIN=https://<replace>.kinde.com # This is the domain you setup at kinde
export KINDE_CLIENT_ID=<replace> # the id for the client connecting to Kinde
export KINDE_CLIENT_SECRET=<replace> # the secret used to authenticate the client against Kinde
```

##### By .env file config

Place this .env file in the directory from which you run your service.

```shell
KINDE_DOMAIN=https://<replace>.kinde.com
KINDE_CLIENT_ID=<replace>
KINDE_CLIENT_SECRET=<replace>
```
##### Programmatic configuration

If you want to pass in configuration programmatically, the KindeClientBuilder supports this, use the following approach.
```java
KindeClient kindeClient = KindeClientBuilder
        .builder()
        .domain("<replace>")
        .clientId("<replace>")
        .clientSecret("<replace>")
        .build();
```

##### Java Code to retrieve an M2M token.
The example below details how to implement a server level token request. This is needed for M2M communication and authorization.
```java
KindeClient kindeClient = KindeClientBuilder
        .builder()
        .build();
KindeClientSession kindeClientSession = kindeClient.clientSession();
KindeTokens tokens = kindeClientSession.retrieveTokens();
        
```

### User Code Authorization Example (PKCE)

To authenticate a user on a client, the appropriate configuration must be in place.

##### By shell export

Run these exports before running your service.

```shell
export KINDE_DOMAIN=https://<replace>.kinde.com # This is the domain you setup at kinde
export KINDE_CLIENT_ID=<replace> # the id for the client connecting to Kinde
export KINDE_CLIENT_SECRET=<replace> # the secret used to authenticate the client against Kinde
export KINDE_REDIRECT_URI=openid # the open id
```

##### By .env file config

Place this .env file in the directory from which you run your service.

```shell
KINDE_DOMAIN=https://<replace>.kinde.com
KINDE_CLIENT_ID=<replace>
KINDE_CLIENT_SECRET=<replace>
KINDE_REDIRECT_URI=<replace>
KINDE_SCOPES=openid
```
##### Programmatic configuration
If you want to pass in configuration programmatically the KindeClientBuilder supports this use the following approach.
```java
KindeClient kindeClient = KindeClientBuilder
        .builder()
        .domain("<replace>")
        .clientId("<replace>")
        .clientSecret("<replace>")
        .redirectUri("replace")
        .addScope("openid")
        .build();
```

##### Java code to generate the redirect URL
Before the PKCE code can be processed, a user must be directed to Kinde to log in. The client library can generate this URL as follows
```java
KindeClient kindeClient = KindeClientBuilder
        .builder()
        .build();
KindeClientSession kindeClientSession = kindeClient.clientSession();
AuthorizationUrl authorizationURL = kindeClientSession.authorizationUrl();
```
The AuthorizationUrl contains the url and CodeVerify information. If using a code grant, the code verify needs to be stored for the redirct call. This can be done using the J2EE session. Here is an example
```java
req.getSession().setAttribute("AuthorizationUrl",authorizationUrl);
resp.sendRedirect(authorizationUrl.getUrl().toString());
```

##### Code to request tokens upon redirect
If it is a code auth, then the AuthorizationUrl needs to be retrieved.
```java
AuthorizationUrl authorizationUrl = (AuthorizationUrl)req.getSession().getAttribute("AuthorizationUrl");
```
The token request looks like the following.
```java
KindeClient kindeClient = KindeClientBuilder
        .builder()
        .build();
KindeTokens tokens = kindeClient.getKindeClient().initClientSession(code,authorizationUrl).retrieveTokens();
```

## Migration
[Follow the migration guide](./MIGRATION.md)

## Sub Projects
The Kinde-Java-Sdk is broken down into subprojects as follows:

| Project Name                                   | Description                   |
|------------------------------------------------|-------------------------------|
| [kinde-core](kinde-core/README.md)             | The Core implementation       |
| [kinde-j2ee](kinde-j2ee/README.md)             | The J2EE SDK implementation   |
| [kinde-management](kinde-management/README.md) | The Management implmentation  |
| [playground](playground/README.md)             | Example projects to work from |


## Publishing

The core team handles publishing.

- [ ] If we need to update the version of the SDK, we will have to update the value of the version in the <version> tag in the pom.xml file.
- [ ] After that, we will need to run mvn clean install.
- [ ] Next, you will need to update the version value in both places - within the -Dversion parameter in the mvn install:install-file command and in the <version> tag in the dependency entry added to the other project's pom.xml. Ensure that both places have the same version value to maintain consistency.

## Contributing

Please refer to Kinde’s [contributing guidelines](https://github.com/kinde-oss/.github/blob/489e2ca9c3307c2b2e098a885e22f2239116394a/CONTRIBUTING.md).

## License

By contributing to Kinde, you agree that your contributions will be licensed under its MIT License.
