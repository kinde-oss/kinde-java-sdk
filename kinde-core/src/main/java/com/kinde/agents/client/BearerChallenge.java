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
        StringBuilder combined = new StringBuilder();
        for (String value : headerValues) {
            if (value != null) {
                if (hasUnclosedQuote(combined.toString()) && startsChallenge(value)) {
                    String candidate = combined + "," + value;
                    if (hasUnclosedQuote(candidate)) {
                        combined.append(',').append(value);
                        continue;
                    }
                    if (closesQuotedValue(value)
                            && parse(candidate) != null) {
                        combined.append(',').append(value);
                        continue;
                    }
                    BearerChallenge challenge = parse(combined.toString());
                    if (challenge != null) {
                        return challenge;
                    }
                    combined.setLength(0);
                }
                if (combined.length() > 0) {
                    combined.append(',');
                }
                combined.append(value);
            }
        }
        if (!hasUnclosedQuote(combined.toString())) {
            return parse(combined.toString());
        }
        // Preserve recovery from a malformed field followed by another challenge.
        combined.setLength(0);
        for (String value : headerValues) {
            if (value == null) {
                continue;
            }
            if (hasUnclosedQuote(value)) {
                BearerChallenge challenge = parse(combined.toString());
                if (challenge != null) {
                    return challenge;
                }
                combined.setLength(0);
                challenge = parse(value);
                if (challenge != null) {
                    return challenge;
                }
            } else {
                if (combined.length() > 0) {
                    combined.append(',');
                }
                combined.append(value);
            }
        }
        return parse(combined.toString());
    }

    private static boolean startsChallenge(String value) {
        int start = skip(value, 0, " \t");
        int end = start;
        while (end < value.length() && " \t,=\"".indexOf(value.charAt(end)) < 0) {
            end++;
        }
        int next = skip(value, end, " \t");
        return end > start && next > end && next < value.length() && value.charAt(next) != '=';
    }

    private static boolean closesQuotedValue(String value) {
        boolean escaped = false;
        int previousNonWhitespace = -1;
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (character == '\\') {
                escaped = true;
            } else if (character == '"') {
                return previousNonWhitespace < 0 || value.charAt(previousNonWhitespace) != '=';
            } else if (character != ' ' && character != '\t') {
                previousNonWhitespace = i;
            }
        }
        return false;
    }

    private static boolean hasUnclosedQuote(String value) {
        boolean quoted = false;
        boolean escaped = false;
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (quoted && character == '\\') {
                escaped = true;
            } else if (character == '"') {
                quoted = !quoted;
            }
        }
        return quoted;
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
