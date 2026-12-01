package com.kinde.agents;

@FunctionalInterface
public interface KindeTokenVerifier {
    KindeAgentAuthContext verify(String token) throws KindeAgentAuthException;
}
