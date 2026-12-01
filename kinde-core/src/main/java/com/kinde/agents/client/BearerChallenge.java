package com.kinde.agents.client;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Parameters of the first {@code Bearer} challenge in one or more {@code WWW-Authenticate} header values. */
record BearerChallenge(Map<String, String> parameters) {

    String error() {
        return parameters.get("error");
    }

    String scope() {
        return parameters.get("scope");
    }

    String resourceMetadata() {
        return parameters.get("resource_metadata");
    }

    static BearerChallenge parse(List<String> headerValues) {
        if (headerValues == null) {
            return null;
        }
        for (String value : headerValues) {
            BearerChallenge challenge = parse(value);
            if (challenge != null) {
                return challenge;
            }
        }
        return null;
    }

    private static BearerChallenge parse(String header) {
        if (header == null) {
            return null;
        }
        Map<String, String> bearer = null;
        boolean inBearer = false;
        boolean afterScheme = false;
        int index = 0;
        int length = header.length();
        while (index < length) {
            int separatorStart = index;
            index = skip(header, index, " \t,");
            if (index >= length) {
                break;
            }
            boolean crossedComma = header.substring(separatorStart, index).indexOf(',') >= 0;
            int start = index;
            while (index < length && " \t,=\"".indexOf(header.charAt(index)) < 0) {
                index++;
            }
            if (index == start) {
                // Stray '=' or '"' (for example token68 padding); skip it.
                index++;
                continue;
            }
            String token = header.substring(start, index);
            int afterToken = skip(header, index, " \t");
            boolean isParameter = afterToken < length && header.charAt(afterToken) == '='
                    && (afterToken + 1 >= length || header.charAt(afterToken + 1) != '=');
            boolean token68 = afterScheme && !crossedComma;
            afterScheme = false;
            if (token68 && !isParameter) {
                continue;
            }
            if (!isParameter) {
                afterScheme = true;
                if (bearer != null) {
                    return new BearerChallenge(bearer);
                }
                inBearer = token.equalsIgnoreCase("Bearer");
                if (inBearer) {
                    bearer = new LinkedHashMap<>();
                }
                continue;
            }
            index = skip(header, afterToken + 1, " \t");
            StringBuilder parameterValue = new StringBuilder();
            if (index < length && header.charAt(index) == '"') {
                index++;
                while (index < length && header.charAt(index) != '"') {
                    if (header.charAt(index) == '\\' && index + 1 < length) {
                        index++;
                    }
                    parameterValue.append(header.charAt(index++));
                }
                if (index == length) {
                    return null;
                }
                index++;
            } else {
                while (index < length && " \t,".indexOf(header.charAt(index)) < 0) {
                    parameterValue.append(header.charAt(index++));
                }
            }
            if (inBearer) {
                bearer.putIfAbsent(token.toLowerCase(Locale.ROOT), parameterValue.toString());
            }
        }
        return bearer == null ? null : new BearerChallenge(bearer);
    }

    private static int skip(String value, int index, String characters) {
        while (index < value.length() && characters.indexOf(value.charAt(index)) >= 0) {
            index++;
        }
        return index;
    }
}
