/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.xsense.internal.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.openhab.binding.xsense.internal.api.CloudResponses.*;

import java.io.EOFException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.http.HttpMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.gson.JsonObject;

/**
 * Tests for {@link XSenseApiClient}.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseApiClientTest {

    private static final byte[] SECRET = "secret".getBytes(StandardCharsets.UTF_8);

    private final HttpClient httpClient = mock(HttpClient.class);
    private final Request request = mock(Request.class, RETURNS_SELF);
    private final XSenseApiClient client = new XSenseApiClient(httpClient);

    @BeforeEach
    public void setUp() {
        when(httpClient.newRequest(anyString())).thenReturn(request);
    }

    private static ContentResponse response(int status, String content) {
        ContentResponse response = mock(ContentResponse.class);
        when(response.getStatus()).thenReturn(status);
        when(response.getContentAsString()).thenReturn(content);
        return response;
    }

    private XSenseApiException loginFailure() {
        return assertThrows(XSenseApiException.class, () -> client.login("user@example.com", "pw"));
    }

    private void loginAndReceive(String apiResponse) throws Exception {
        ContentResponse clientInfo = response(200, CLIENT_INFO_OK);
        ContentResponse challenge = response(200, CHALLENGE_OK);
        ContentResponse tokens = response(200, authenticationResult("token", "refresh", "3600"));
        ContentResponse inventory = response(200, apiResponse);
        when(request.send()).thenReturn(clientInfo, challenge, tokens, inventory);
        client.login("user@example.com", "pw");
    }

    private void loginAndReceiveShadow(ContentResponse... responses) throws Exception {
        loginAndReceive("");
        ContentResponse credentials = response(200, AWS_CREDENTIALS_OK);
        when(request.send()).thenReturn(credentials, responses);
        clearInvocations(request, httpClient);
    }

    private JsonObject readShadow() throws XSenseApiException {
        return client.getStationShadow("eu-central-1", "SBS50sn", "2nd_mainpage");
    }

    @ParameterizedTest
    @ValueSource(strings = { //
            "{\"__type\":\"NotAuthorizedException\",\"message\":\"Incorrect username or password.\"}", //
            "{\"__type\":\"NotAuthorizedException\",\"message\":null}" })
    public void rejectedCredentialsAreAuthenticationFailure(String error) throws Exception {
        assertTrue(rejectedLogin(error).isAuthenticationFailure());
        assertFalse(client.isLoggedIn());
    }

    @ParameterizedTest
    @ValueSource(strings = { //
            "{\"__type\":\"TooManyRequestsException\",\"message\":\"Rate exceeded\"}", //
            "{\"__type\":\"TooManyRequestsException\",\"message\":null}", //
            "{\"__type\":\"TooManyRequestsException\",\"message\":{}}", //
            "{\"__type\":null,\"message\":\"x\"}", //
            "{\"__type\":{},\"message\":\"x\"}", //
            "{\"__type\":[],\"message\":\"x\"}" })
    public void otherOrMalformedCognitoErrorIsNoAuthenticationFailure(String error) throws Exception {
        assertFalse(rejectedLogin(error).isAuthenticationFailure());
    }

    private XSenseApiException rejectedLogin(String cognitoError) throws Exception {
        ContentResponse clientInfo = response(200, CLIENT_INFO_OK);
        ContentResponse error = response(400, cognitoError);
        when(request.send()).thenReturn(clientInfo, error);
        return loginFailure();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = { //
            "{\"reCode\":500,\"errCode\":\"10000020\",\"reMsg\":\"x\"} | true", //
            "{\"reCode\":500,\"errCode\":\"99999999\",\"reMsg\":\"x\"} | false", //
            "{\"reCode\":200,\"reData\":{\"clientId\":\"cid\"}} | false", //
            "not json | false" })
    public void unusableClientInfoResponseFailsLogin(String content, boolean authenticationFailure) throws Exception {
        ContentResponse response = response(200, content);
        when(request.send()).thenReturn(response);

        assertEquals(authenticationFailure, loginFailure().isAuthenticationFailure());
    }

    @ParameterizedTest
    @CsvSource({ "503,<html>Service Unavailable</html>", "302,''" })
    public void httpErrorStatusFailsLoginAndRedirectsAreNotFollowed(int status, String content) throws Exception {
        ContentResponse response = response(status, content);
        when(request.send()).thenReturn(response);

        XSenseApiException e = loginFailure();
        assertFalse(e.isAuthenticationFailure());
        assertTrue(String.valueOf(e.getMessage()).contains(String.valueOf(status)));
        verify(request).followRedirects(false);
        verify(request, times(1)).send();
    }

    @Test
    public void timeoutIsNoAuthenticationFailure() throws Exception {
        when(request.send()).thenThrow(new TimeoutException());

        assertFalse(loginFailure().isAuthenticationFailure());
    }

    @Test
    public void connectionFailureIsReportedWithoutHttpClientDetails() throws Exception {
        when(request.send()).thenThrow(new ExecutionException(new EOFException("HttpConnectionOverHTTP@1a2b3c")));

        XSenseApiException e = loginFailure();

        String message = String.valueOf(e.getMessage());
        assertFalse(message.contains("HttpConnectionOverHTTP"), message);
        assertTrue(message.endsWith("connection closed by the server"), message);
        assertFalse(e.isAuthenticationFailure());
    }

    @Test
    public void apiCallWithoutLoginIsAuthenticationFailureWithoutRequest() throws Exception {
        XSenseApiException e = assertThrows(XSenseApiException.class, client::getHouses);
        assertTrue(e.isAuthenticationFailure());
        verify(request, never()).send();
    }

    /**
     * Malformed authentication results must fail with a controlled error instead of an unchecked
     * exception, and must not be reported as wrong credentials.
     */
    @ParameterizedTest
    @ValueSource(strings = { //
            "{\"ExpiresIn\":3600}", //
            "{\"AccessToken\":null,\"ExpiresIn\":3600}", //
            "{\"AccessToken\":\"\",\"ExpiresIn\":3600}", //
            "{\"AccessToken\":\"token\",\"ExpiresIn\":\"soon\"}", //
            "{\"AccessToken\":\"token\",\"ExpiresIn\":true}", //
            "{\"AccessToken\":\"token\",\"ExpiresIn\":0}", //
            "{\"AccessToken\":\"token\",\"ExpiresIn\":-1}" })
    public void malformedAuthenticationResultFailsLogin(String authenticationResult) throws Exception {
        ContentResponse clientInfo = response(200, CLIENT_INFO_OK);
        ContentResponse challenge = response(200, CHALLENGE_OK);
        ContentResponse result = response(200, "{\"AuthenticationResult\":" + authenticationResult + "}");
        when(request.send()).thenReturn(clientInfo, challenge, result);

        assertFalse(loginFailure().isAuthenticationFailure());
        assertFalse(client.isLoggedIn());
    }

    @Test
    public void tooLargeTokenValidityIsLimitedAndLoginSucceeds() throws Exception {
        ContentResponse clientInfo = response(200, CLIENT_INFO_OK);
        ContentResponse challenge = response(200, CHALLENGE_OK);
        ContentResponse tokens = response(200, authenticationResult("token", "refresh", "9223372036854775807"));
        ContentResponse houses = response(200, apiResponse("[]"));
        when(request.send()).thenReturn(clientInfo, challenge, tokens, houses);

        client.login("user@example.com", "pw");

        assertTrue(client.isLoggedIn());
        assertTrue(client.getHouses().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "-1", "us east-1", "evil.example/" })
    public void invalidRegionFailsLoginBeforeCognitoIsContacted(String region) throws Exception {
        ContentResponse clientInfo = response(200, CLIENT_INFO_OK.replace("\"us-east-1\"", "\"" + region + "\""));
        when(request.send()).thenReturn(clientInfo);

        assertFalse(loginFailure().isAuthenticationFailure());
        verify(request, times(1)).send();
    }

    @ParameterizedTest
    @ValueSource(strings = { "null", "[{\"houseId\":\"h1\"},null]" })
    public void missingHouseListOrNullHouseIsRejected(String houses) throws Exception {
        loginAndReceive(apiResponse(houses));

        assertFalse(assertThrows(XSenseApiException.class, client::getHouses).isAuthenticationFailure());
    }

    @ParameterizedTest
    @ValueSource(strings = { //
            "{\"stations\":[null]}", //
            "{\"stations\":[{\"stationSn\":\"s1\"},null]}", //
            "{\"stations\":[{\"stationSn\":\"s1\",\"devices\":[{\"deviceSn\":\"d1\"},null]}]}" })
    public void nullStationOrDeviceIsRejected(String stations) throws Exception {
        loginAndReceive(apiResponse(stations));

        assertFalse(assertThrows(XSenseApiException.class, () -> client.getStations("h1")).isAuthenticationFailure());
    }

    @Test
    public void stationWithoutDevicesIsAccepted() throws Exception {
        loginAndReceive(apiResponse("{\"stations\":[{\"stationSn\":\"s1\"}]}"));

        assertNotNull(client.getStations("h1").stations);
    }

    @Test
    public void failedTokenRefreshKeepsSessionAndNextCallRecovers() throws Exception {
        ContentResponse clientInfo = response(200, CLIENT_INFO_OK);
        ContentResponse challenge = response(200, CHALLENGE_OK);
        // Within the expiry margin right away, so the next API call has to refresh the token
        ContentResponse expiringToken = response(200, authenticationResult("token-1", "refresh-1", "60"));
        ContentResponse invalidRefresh = response(200, authenticationResult("token-2", "refresh-2", "\"soon\""));
        ContentResponse validRefresh = response(200, authenticationResult("token-3", "refresh-3", "3600"));
        ContentResponse houses = response(200, apiResponse("[{\"houseId\":\"h1\"}]"));
        when(request.send()).thenReturn(clientInfo, challenge, expiringToken, //
                invalidRefresh, challenge, invalidRefresh, // refresh and the fallback login both fail
                validRefresh, houses);
        client.login("user@example.com", "pw");

        XSenseApiException e = assertThrows(XSenseApiException.class, client::getHouses);
        assertFalse(e.isAuthenticationFailure());
        assertTrue(client.isLoggedIn());

        assertEquals(1, client.getHouses().size());
        // 3 requests for the login, 3 for the failed refresh, 2 for the successful refresh and the API call
        verify(request, times(8)).send();
    }

    @Test
    public void calculateMacHashesParameterValuesInOrderWithSecret() throws Exception {
        LinkedHashMap<String, String> params = new LinkedHashMap<>();
        params.put("a", "1");
        params.put("b", "2");
        // MD5("12" + "secret")
        assertEquals("f71fdbb0a8d84142eb57a95ed0474f9f", XSenseApiClient.calculateMac(params, SECRET));
    }

    @Test
    public void decodeClientSecretStripsGarbageBytes() throws Exception {
        // 4 leading garbage bytes + "mysecret" + 1 trailing garbage byte
        byte[] secret = XSenseApiClient.decodeClientSecret("AAECA215c2VjcmV0/w==");
        assertEquals("mysecret", new String(secret, StandardCharsets.UTF_8));
    }

    @Test
    public void decodeClientSecretTooShortThrows() {
        String encoded = Base64.getEncoder().encodeToString(new byte[5]);
        assertThrows(XSenseApiException.class, () -> XSenseApiClient.decodeClientSecret(encoded));
    }

    @Test
    public void decodeClientSecretInvalidBase64Throws() {
        assertThrows(XSenseApiException.class, () -> XSenseApiClient.decodeClientSecret("not-base64!!"));
    }

    @Test
    public void stationShadowIsReadWithoutFollowingRedirects() throws Exception {
        loginAndReceiveShadow(response(200, "{\"state\":{}}"));

        assertTrue(readShadow().has("state"));
        verify(httpClient).newRequest("https://eu-central-1.x-sense-iot.com/things/SBS50sn/shadow?name=2nd_mainpage");
        verify(request).method(HttpMethod.GET);
        verify(request, times(2)).followRedirects(false);
        verify(request, times(2)).send();
    }

    @Test
    public void rejectedAwsCredentialsAreRenewedOnce() throws Exception {
        ContentResponse rejected = response(403, "");
        ContentResponse credentials = response(200, AWS_CREDENTIALS_OK);
        loginAndReceiveShadow(rejected, credentials, response(200, "{\"state\":{}}"));

        assertTrue(readShadow().has("state"));
        verify(request, times(4)).send();
    }

    @Test
    public void permanentlyRejectedShadowRequestIsNoAuthenticationFailure() throws Exception {
        ContentResponse rejected = response(403, "");
        ContentResponse credentials = response(200, AWS_CREDENTIALS_OK);
        loginAndReceiveShadow(rejected, credentials, rejected);

        XSenseApiException e = assertThrows(XSenseApiException.class, this::readShadow);
        assertFalse(e.isAuthenticationFailure());
        verify(request, times(4)).send();
    }

    @ParameterizedTest
    @CsvSource({ "404,{}", "302,{}", "500,{}", "200,''", "200,null", "200,[]", "200,no json" })
    public void unusableShadowResponseIsNoAuthenticationFailure(int status, String content) throws Exception {
        loginAndReceiveShadow(response(status, content));

        assertFalse(assertThrows(XSenseApiException.class, this::readShadow).isAuthenticationFailure());
    }

    @Test
    public void shadowIsNotRequestedFromAnInvalidRegion() throws Exception {
        loginAndReceiveShadow(response(200, "{}"));

        assertThrows(XSenseApiException.class,
                () -> client.getStationShadow("evil.example/", "SBS50sn", "2nd_mainpage"));
        verify(httpClient, never()).newRequest(contains("evil.example"));
    }

    @Test
    public void liveConnectionHeadersSignTheHandshakeWithTheSessionToken() throws Exception {
        loginAndReceiveShadow();

        Map<String, String> headers = client.liveConnectionHeaders("eu-central-1", "live.example.com");

        assertEquals(Set.of("X-Amz-Security-Token", "X-Amz-Date", "Authorization"), headers.keySet());
        assertEquals("session-token", headers.get("X-Amz-Security-Token"));
        String authorization = String.valueOf(headers.get("Authorization"));
        assertTrue(authorization.contains("/eu-central-1/iotdata/aws4_request"));
        assertTrue(authorization.contains("SignedHeaders=host;x-amz-date;x-amz-security-token,"));
    }

    @ParameterizedTest
    @CsvSource({ "evil.example/,live.example.com", "eu-central-1,live.example.com/path", "eu-central-1,localhost" })
    public void liveConnectionIsNotSignedForAnInvalidRegionOrHost(String region, String host) throws Exception {
        loginAndReceiveShadow();

        assertThrows(XSenseApiException.class, () -> client.liveConnectionHeaders(region, host));
        verifyNoInteractions(httpClient);
    }

    @Test
    public void shadowUpdateFailureDoesNotExposeTheResponse() throws Exception {
        ContentResponse rejected = response(403, "x-amz-security-token:session-token");
        ContentResponse credentials = response(200, AWS_CREDENTIALS_OK);
        loginAndReceiveShadow(rejected, credentials, rejected);

        XSenseApiException e = assertThrows(XSenseApiException.class,
                () -> client.updateStationShadow("eu-central-1", "SBS50sn", "2nd_appmode", "{}"));
        assertFalse(String.valueOf(e.getMessage()).contains("session-token"));
        verify(httpClient, times(2))
                .newRequest("https://eu-central-1.x-sense-iot.com/things/SBS50sn/shadow?name=2nd_appmode");
    }

    @Test
    public void incompleteAwsCredentialsAreRejected() throws Exception {
        loginAndReceive(apiResponse("{\"accessKeyId\":\"key-id\"}"));

        assertThrows(XSenseApiException.class, this::readShadow);
        verify(httpClient, never()).newRequest(contains("/things/"));
    }

    @Test
    public void shadowUrlEncodesUnsafeCharacters() {
        assertEquals("https://eu-central-1.x-sense-iot.com/things/SBS50%2F..%20x/shadow?name=a%26b",
                XSenseApiClient.shadowUrl("eu-central-1", "SBS50/.. x", "a&b"));
    }

    @ParameterizedTest
    @CsvSource({ "2026-07-12 10:15:00+00:00,2026-07-12T10:15:00Z", "2026-07-12 10:15:00+02:00,2026-07-12T08:15:00Z",
            "2026-07-12 10:15:00Z,2026-07-12T10:15:00Z", ",1970-01-01T00:00:00Z", "'',1970-01-01T00:00:00Z",
            "not-a-date,1970-01-01T00:00:00Z", "2026-07-12 10:15:00,1970-01-01T00:00:00Z" })
    public void awsExpirationIsParsedOrFallsBackToTheEpoch(@Nullable String expiration, Instant expected) {
        assertEquals(expected, XSenseApiClient.parseAwsExpiration(expiration));
    }

    @Test
    public void failedLoginDropsThePreviousSession() throws Exception {
        ContentResponse clientInfo = response(200, CLIENT_INFO_OK);
        ContentResponse challenge = response(200, CHALLENGE_OK);
        ContentResponse tokens = response(200, authenticationResult("token", "refresh", "3600"));
        ContentResponse unavailable = response(503, "");
        when(request.send()).thenReturn(clientInfo, challenge, tokens, unavailable);
        client.login("user@example.com", "pw");
        assertTrue(client.isLoggedIn());

        loginFailure();

        assertFalse(client.isLoggedIn());
    }
}
