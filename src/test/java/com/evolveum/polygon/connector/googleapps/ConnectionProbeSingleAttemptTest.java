package com.evolveum.polygon.connector.googleapps;

import org.identityconnectors.framework.common.exceptions.ConnectionFailedException;
import org.testng.annotations.Test;

import static com.evolveum.polygon.connector.googleapps.GoogleApiMockServer.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * test() is a probe: it answers after one attempt, without the executor's retries and
 * backoff, and reports a failure as a connection error.
 */
public class ConnectionProbeSingleAttemptTest extends GoogleAppsConnectorTestBase {

    private static final String USERS = "/admin/directory/v1/users";

    private static void stubUsers(int status, String body) {
        stubFor(get(urlPathEqualTo(USERS))
                .willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body)));
    }

    @Test
    public void serverErrorFailsAfterOneAttempt() {
        stubUsers(503, "{\"error\":{\"code\":503,\"message\":\"Backend Error\",\"errors\":[{\"reason\":\"backendError\"}]}}");

        long started = System.nanoTime();
        Throwable failure = catchThrowable(() -> connectorFacade.test());
        long seconds = (System.nanoTime() - started) / 1_000_000_000L;

        assertThat(failure).isInstanceOf(ConnectionFailedException.class)
                .hasMessageStartingWith("Google Directory API probe failed: ");
        GoogleApiMockServer.verify(1, getRequestedFor(urlPathEqualTo(USERS)));
        // the executor's backoff alone is 15 s over four retries
        assertThat(seconds).isLessThan(5);
    }

    @Test
    public void forbiddenIsAConnectionFailure() {
        stubUsers(403, "{\"error\":{\"code\":403,\"message\":\"Not Authorized to access this resource/api\","
                + "\"errors\":[{\"reason\":\"forbidden\"}]}}");

        Throwable failure = catchThrowable(() -> connectorFacade.test());

        assertThat(failure).isInstanceOf(ConnectionFailedException.class)
                .hasMessageContaining("Not Authorized to access this resource/api");
        GoogleApiMockServer.verify(1, getRequestedFor(urlPathEqualTo(USERS)));
    }

    @Test
    public void answerPassesWithOneMinimalCall() {
        stubUsers(200, "{\"users\":[{\"id\":\"user001\"}]}");

        connectorFacade.test();

        GoogleApiMockServer.verify(1, getRequestedFor(urlPathEqualTo(USERS)));
    }
}
