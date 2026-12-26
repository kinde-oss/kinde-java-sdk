# Spring Boot SDK Library

Welcome to the Spring Boot SDK Library!

## Overview

This project consists of a Spring Boot core responsible for configuring a Spring Boot project to use Kinde PKCE authentication, alongside the Kinde-Springboot-Starter project, which wraps the core and bootstraps spring.

## PKCE Authentication

PKCE authentication is a crucial part of securing OAuth 2.0 flows, and our library currently provides robust support for it. If you need to implement PKCE authentication in your Spring Boot application, this library is here to help.

## Features

- **Authentication**: This library configures spring to use Kinde for authentication.
- **Authorization**: This library configures spring to use Kinde for authorization.
- **Feature Flags**: This library provides access to the Kinde feature flags.

## Sub Projects

| Project                  | URL                                                    |
| ------------------------ |--------------------------------------------------------|
| kinde-springboot-core    | [kinde-springboot-core](./kinde-springboot-core)       |
| kinde-springboot-starter | [kinde-springboot-starter](./kinde-springboot-starter) |

## Kinde AI agent authentication

The Spring Boot integration is part of `kinde-springboot-core`. Enable it with
`kinde.agent-auth.enabled=true`, configure the Kinde domain, application client
credentials, and the exact resource URL, then add the exposed `KindeAgentAuthFilter`
to the security chain protecting that resource. The filter is not registered globally.

`verification` defaults to `introspection`. To use the existing Spring `JwtDecoder`,
set `verification: jwt`; configure its issuer as the bare Kinde domain, not the scoped
agent issuer (`/oauth2/agents/{applicationClientId}`). The SDK also checks the token
audience against the configured resource URL. Local JWT validation cannot detect a
revoked token before it expires; use introspection when revocation must take effect
immediately.

The integration serves protected-resource metadata at
`/.well-known/oauth-protected-resource` and its path-suffixed form. See the [Java SDK
agent authentication guide](../README.md#kinde-agent-authentication-cimd-dcr-and-mcp)
for configuration and filter examples.

When using the agent-client callback controller in a multi-instance deployment, route
callbacks to the same instance that began authorization. Pending OAuth state and PKCE
verifiers are instance-local; a shared `KindeAgentStore` does not replace callback affinity.
