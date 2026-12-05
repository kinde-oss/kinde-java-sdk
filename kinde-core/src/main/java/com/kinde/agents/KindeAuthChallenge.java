package com.kinde.agents;

public final class KindeAuthChallenge {
    private KindeAuthChallenge() {
    }

    public static String missingToken(String metadataUrl) {
        return "Bearer resource_metadata=\"" + quote(metadataUrl) + "\"";
    }

    public static String invalidToken(String metadataUrl) {
        return "Bearer error=\"invalid_token\", error_description=\"The access token is invalid\", resource_metadata=\""
                + quote(metadataUrl) + "\"";
    }

    public static String insufficientScope(String scope, String metadataUrl) {
        return "Bearer error=\"insufficient_scope\", scope=\"" + quote(scope)
                + "\", resource_metadata=\"" + quote(metadataUrl) + "\"";
    }

    private static String quote(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
