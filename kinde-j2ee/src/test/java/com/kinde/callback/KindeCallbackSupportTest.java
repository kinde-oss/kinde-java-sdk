package com.kinde.callback;

import com.kinde.authorization.AuthorizationUrl;
import com.kinde.callback.KindeCallbackSupport.CallbackResult;
import com.kinde.stepup.AuthenticationContext;
import com.kinde.token.KindeTokens;
import org.junit.Test;

import java.net.URL;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class KindeCallbackSupportTest {

    /** A clock that moves one second forward every time it is read. */
    private static final class TickingClock extends Clock {
        private long next;

        TickingClock(long start) {
            this.next = start;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochSecond(next++);
        }
    }

    private static KindeTokens tokens(String acr, long authTime) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("sub", "kp_1");
        claims.put("acr", acr);
        claims.put("auth_time", authTime);
        KindeTokens tokens = mock(KindeTokens.class);
        when(tokens.getAuthenticationContext(anyBoolean())).thenAnswer(invocation ->
                AuthenticationContext.fromClaims(claims, (Map<String, Object>) null, invocation.getArgument(0)));
        return tokens;
    }

    private static AuthorizationUrl pending(int maxAge, long requestedAt) throws Exception {
        return new AuthorizationUrl(new URL("https://example.kinde.com/oauth2/auth"), null, "s", "mfa", maxAge, requestedAt);
    }

    @Test
    public void theClockIsReadOnceForBothAges() throws Exception {
        // Sent at 1000, verified at 1000, checked at 1005. Reading the clock a second time
        // (1006) for the authentication's age would reject this valid verification.
        CallbackResult result = KindeCallbackSupport.checkCallback(
                tokens("mfa", 1_000L), "mfa", 0, pending(0, 1_000L), true, new TickingClock(1_005L));

        assertEquals(CallbackResult.MET, result);
    }

    @Test
    public void anAuthenticationFromBeforeTheRequestStillFails() throws Exception {
        CallbackResult result = KindeCallbackSupport.checkCallback(
                tokens("mfa", 990L), "mfa", 0, pending(0, 1_000L), true, new TickingClock(1_005L));

        assertEquals(CallbackResult.UNMET, result);
    }

    @Test
    public void theRequiredContextIsStillChecked() throws Exception {
        CallbackResult result = KindeCallbackSupport.checkCallback(
                tokens(null, 1_002L), "mfa", 0, pending(0, 1_000L), true, new TickingClock(1_005L));

        assertEquals(CallbackResult.UNMET, result);
    }

    private static CallbackResult check(String acr, long authTime, int maxAge, long requestedAt, long now) throws Exception {
        return KindeCallbackSupport.checkCallback(
                tokens(acr, authTime), "mfa", maxAge, pending(maxAge, requestedAt), true, new TickingClock(now));
    }

    @Test
    public void aPositiveMaxAgeIsStrict() throws Exception {
        assertEquals(CallbackResult.MET, check("mfa", 1_000L, 300, 900L, 1_300L));
        // Verified after the request, but too long ago
        assertEquals(CallbackResult.UNMET, check("mfa", 1_000L, 300, 900L, 1_301L));
    }

    @Test
    public void onlyASignInThatWasRecentEnoughWhenSentExpiresInFlight() throws Exception {
        // 300 old when sent, 301 at the callback
        assertEquals(CallbackResult.EXPIRED_IN_FLIGHT, check("mfa", 1_000L, 300, 1_300L, 1_301L));
        // Already 301 old when sent, as it is for a restarted request
        assertEquals(CallbackResult.UNMET, check("mfa", 1_000L, 300, 1_301L, 1_302L));
        // Too weak: asking again for the age would not help
        assertEquals(CallbackResult.UNMET, check(null, 1_000L, 300, 1_300L, 1_301L));
    }

    @Test
    public void maxAgeZeroRejectsASignInFromBeforeTheRequestAfterABackwardClockStep() throws Exception {
        // Request at 1_000_020, the clock then steps back: callback read at 1_000_010, auth_time 1_000_015
        assertEquals(CallbackResult.UNMET, KindeCallbackSupport.checkCallback(
                tokens("mfa", 1_000_015L), "mfa", 0, pending(0, 1_000_020L), true, new TickingClock(1_000_010L)));
        // The same step with a sign-in after the request still passes
        assertEquals(CallbackResult.MET, KindeCallbackSupport.checkCallback(
                tokens("mfa", 1_000_025L), "mfa", 0, pending(0, 1_000_020L), true, new TickingClock(1_000_010L)));
    }

    @Test
    public void requirementsCombineToTheStrongerContextAndStricterAge() {
        assertEquals("phr", KindeCallbackSupport.strongerAcr("phr", "mfa"));
        assertEquals("phr", KindeCallbackSupport.strongerAcr("mfa", "phr"));
        assertEquals("mfa", KindeCallbackSupport.strongerAcr("urn:okta:loa:2fa:any", null));
        assertEquals(null, KindeCallbackSupport.strongerAcr(null, null));
        assertEquals(Integer.valueOf(30), KindeCallbackSupport.stricterMaxAge(600, 30));
        assertEquals(Integer.valueOf(0), KindeCallbackSupport.stricterMaxAge(null, 0));
        assertEquals(null, KindeCallbackSupport.stricterMaxAge(null, null));
    }
}
