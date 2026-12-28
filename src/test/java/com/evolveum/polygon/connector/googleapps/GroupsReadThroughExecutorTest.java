package com.evolveum.polygon.connector.googleapps;

import org.identityconnectors.framework.common.exceptions.ConnectorException;
import org.identityconnectors.framework.common.exceptions.UnknownUidException;
import org.identityconnectors.framework.common.objects.Attribute;
import org.identityconnectors.framework.common.objects.ConnectorObject;
import org.identityconnectors.framework.common.objects.ObjectClass;
import org.identityconnectors.framework.common.objects.OperationOptions;
import org.identityconnectors.framework.common.objects.OperationOptionsBuilder;
import org.identityconnectors.framework.common.objects.Uid;
import org.testng.annotations.Test;

import static com.evolveum.polygon.connector.googleapps.GoogleApiMockServer.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * The groups of an account are read through the executor, so a one-off
 * 400 failedPrecondition on a later page is retried with the same page token, and a
 * 404 on groups.list never reads as "the account is gone".
 */
public class GroupsReadThroughExecutorTest extends GoogleAppsConnectorTestBase {

    private static final String FAILED_PRECONDITION = "{\"error\":{\"code\":400,"
            + "\"message\":\"Precondition check failed.\",\"errors\":[{\"domain\":\"global\","
            + "\"message\":\"Precondition check failed.\",\"reason\":\"failedPrecondition\"}]}}";

    private static final OperationOptions GROUPS_ONLY = new OperationOptionsBuilder()
            .setAttributesToGet("__GROUPS__").build();

    private void stubUser() {
        stubFor(get(urlPathEqualTo("/admin/directory/v1/users/user001"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"user001\",\"primaryEmail\":\"user@example.com\"}")));
    }

    @Test
    public void oneOffFailedPreconditionOnSecondPageKeepsThePage() {
        stubUser();
        stubFor(get(urlPathEqualTo("/admin/directory/v1/groups")).withQueryParam("userKey", equalTo("user001"))
                .withQueryParam("pageToken", absent())
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"groups\":[{\"id\":\"g1\",\"email\":\"a@example.com\"}],\"nextPageToken\":\"p2\"}")));
        stubFor(get(urlPathEqualTo("/admin/directory/v1/groups")).withQueryParam("pageToken", equalTo("p2"))
                .inScenario("fp").whenScenarioStateIs(STARTED).willSetStateTo("recovered")
                .willReturn(aResponse().withStatus(400).withHeader("Content-Type", "application/json")
                        .withBody(FAILED_PRECONDITION)));
        stubFor(get(urlPathEqualTo("/admin/directory/v1/groups")).withQueryParam("pageToken", equalTo("p2"))
                .inScenario("fp").whenScenarioStateIs("recovered")
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"groups\":[{\"id\":\"g2\",\"email\":\"b@example.com\"}]}")));

        ConnectorObject user = connectorFacade.getObject(ObjectClass.ACCOUNT, new Uid("user001"), GROUPS_ONLY);

        Attribute groups = user.getAttributeByName("__GROUPS__");
        assertThat(groups.getValue()).hasSize(2);
        GoogleApiMockServer.verify(1, getRequestedFor(urlPathEqualTo("/admin/directory/v1/groups"))
                .withQueryParam("pageToken", absent()));
        GoogleApiMockServer.verify(2, getRequestedFor(urlPathEqualTo("/admin/directory/v1/groups"))
                .withQueryParam("userKey", equalTo("user001")).withQueryParam("pageToken", equalTo("p2")));
    }

    @Test
    public void notFoundOnGroupsListIsNotUnknownUid() {
        stubUser();
        stubFor(get(urlPathEqualTo("/admin/directory/v1/groups")).withQueryParam("userKey", equalTo("user001"))
                .willReturn(aResponse().withStatus(404).withHeader("Content-Type", "application/json")
                        .withBody("{\"error\":{\"code\":404,\"message\":\"Not found\"}}")));

        Throwable failure = catchThrowable(
                () -> connectorFacade.getObject(ObjectClass.ACCOUNT, new Uid("user001"), GROUPS_ONLY));

        // UnknownUidException would make midPoint treat the account itself as deleted
        assertThat(failure).isInstanceOf(ConnectorException.class).isNotInstanceOf(UnknownUidException.class);
    }
}
