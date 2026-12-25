package com.kinde.agents.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;

class BearerChallengeTest {

    @Test
    void readsRepeatedFieldsAsOneChallengeWithoutCrossingTheNextScheme() {
        BearerChallenge challenge = BearerChallenge.parse(List.of(
                "Basic realm=\"x\", Bearer realm=\"docs, \\\"internal\\\"\"",
                "error \t= \"insufficient_scope\"",
                "scope=\"write\", Basic realm=\"other\", error=\"invalid_token\"",
                "scope=\"wrong\""));

        assertEquals("docs, \"internal\"", challenge.parameters().get("realm"));
        assertEquals("insufficient_scope", challenge.error());
        assertEquals("write", challenge.scope());
        assertNull(BearerChallenge.parse(List.of(
                "Bearer realm=\"docs\"", "Basic realm=\"other\", error=\"invalid_token\"")).error());
    }

    @Test
    void combinesFieldValuesEvenInsideQuotedParameters() {
        BearerChallenge challenge = BearerChallenge.parse(List.of(
                "Bearer realm=\"docs", "internal\", error=\"insufficient_scope\"", "scope=\"write\""));

        assertEquals("docs,internal", challenge.parameters().get("realm"));
        assertEquals("insufficient_scope", challenge.error());
        assertEquals("write", challenge.scope());
    }

    @Test
    void preservesWhitespaceInQuotedContinuationBeforeRecoveringAnotherChallenge() {
        BearerChallenge challenge = BearerChallenge.parse(List.of(
                "Bearer realm=\"docs", "internal team\", error=\"insufficient_scope\"", "scope=\"write\""));

        assertEquals("docs,internal team", challenge.parameters().get("realm"));
        assertEquals("insufficient_scope", challenge.error());
        assertEquals("write", challenge.scope());
    }

    @Test
    void preservesWhitespaceAcrossMultipleQuotedContinuationFields() {
        BearerChallenge challenge = BearerChallenge.parse(List.of(
                "Bearer realm=\"docs", "internal team", "guide\", error=\"insufficient_scope\", scope=\"write\""));

        assertEquals("docs,internal team,guide", challenge.parameters().get("realm"));
        assertEquals("insufficient_scope", challenge.error());
        assertEquals("write", challenge.scope());
    }

    @Test
    void preservesQuotedContinuationEndingWithEquals() {
        BearerChallenge challenge = BearerChallenge.parse(List.of(
                "Bearer realm=\"a", "internal team=\", error=\"insufficient_scope\"", "scope=\"write\""));

        assertEquals("insufficient_scope", challenge.error());
        assertEquals("write", challenge.scope());
    }

    @Test
    void skipsMalformedFieldBeforeAnotherChallenge() {
        BearerChallenge challenge = BearerChallenge.parse(List.of(
                "Bearer error=\"insufficient_scope", "Bearer error=\"invalid_token\""));

        assertEquals("invalid_token", challenge.error());
    }

    @Test
    void malformedFieldsDoNotHideAValidChallenge() {
        BearerChallenge challenge = BearerChallenge.parse(List.of(
                "Basic realm=\"bad", "Bearer error=\"insufficient_scope\", scope=\"write\"",
                "Basic realm=\"also bad"));
        assertEquals("insufficient_scope", challenge.error());
        assertEquals("write", challenge.scope());
    }
}
