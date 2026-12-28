package com.evolveum.polygon.connector.googleapps;

import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.google.api.services.directory.Directory;
import com.google.api.services.directory.model.Groups;
import com.google.api.services.directory.model.User;
import org.identityconnectors.framework.common.exceptions.ConnectorException;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * A one-off 400 failedPrecondition on groups.list must not fail the read,
 * a persistent one must still fail it with a plain ConnectorException carrying the Google
 * text, and nothing else is retried on 400.
 */
public class FailedPreconditionRetryTest {

    private static final String FAILED_PRECONDITION = "{\"error\":{\"code\":400,"
            + "\"message\":\"Precondition check failed.\",\"errors\":[{\"domain\":\"global\","
            + "\"message\":\"Precondition check failed.\",\"reason\":\"failedPrecondition\"}],"
            + "\"status\":\"FAILED_PRECONDITION\"}}";

    private static final String BAD_REQUEST = "{\"error\":{\"code\":400,"
            + "\"message\":\"Bad Request\",\"errors\":[{\"domain\":\"global\","
            + "\"message\":\"Bad Request\",\"reason\":\"badRequest\"}]}}";

    private static final String GROUPS = "{\"groups\":[{\"id\":\"g1\",\"email\":\"g1@example.com\"}]}";

    @Test
    public void oneOffFailedPreconditionOnGroupsListIsRetried() throws Exception {
        Fixture fixture = new Fixture(new Object[]{400, FAILED_PRECONDITION}, new Object[]{200, GROUPS});

        Groups groups = fixture.executor.execute(fixture.groupsList(), returning());

        assertThat(groups.getGroups()).hasSize(1);
        assertThat(fixture.transport.attempts).isEqualTo(2);
        assertThat(fixture.delays).hasSize(1);
    }

    @Test
    public void persistentFailedPreconditionStillFailsWithTheGoogleText() throws Exception {
        Fixture fixture = new Fixture(new Object[]{400, FAILED_PRECONDITION});

        Throwable failure = catchThrowable(() -> fixture.executor.execute(fixture.groupsList(), returning()));

        // exactly ConnectorException: neither retryable nor "the account is gone"
        assertThat(failure).isExactlyInstanceOf(ConnectorException.class)
                .hasCauseInstanceOf(GoogleJsonResponseException.class);
        assertThat(failure.getMessage()).containsIgnoringCase("Precondition check failed");
        // the first call and four retries, with the same backoff as 5xx
        assertThat(fixture.transport.attempts).isEqualTo(5);
        assertThat(fixture.delays).hasSize(4);
    }

    @Test
    public void otherBadRequestOnGroupsListIsNotRetried() throws Exception {
        Fixture fixture = new Fixture(new Object[]{400, BAD_REQUEST});

        Throwable failure = catchThrowable(() -> fixture.executor.execute(fixture.groupsList(), returning()));

        assertThat(failure).isInstanceOf(ConnectorException.class);
        assertThat(fixture.transport.attempts).isEqualTo(1);
        assertThat(fixture.delays).isEmpty();
    }

    @Test
    public void failedPreconditionOutsideGroupsListIsNotRetried() throws Exception {
        Fixture fixture = new Fixture(new Object[]{400, FAILED_PRECONDITION});

        Throwable failure = catchThrowable(() -> fixture.executor.execute(
                fixture.directory.users().get("user-id"),
                new RequestResultHandler<Directory.Users.Get, User, User>() {
                    @Override
                    public User handleResult(Directory.Users.Get request, User value) {
                        return value;
                    }
                }));

        // other requests keep their behaviour
        assertThat(failure).isInstanceOf(ConnectorException.class);
        assertThat(fixture.transport.attempts).isEqualTo(1);
        assertThat(fixture.delays).isEmpty();
    }

    private static RequestResultHandler<Directory.Groups.List, Groups, Groups> returning() {
        return new RequestResultHandler<Directory.Groups.List, Groups, Groups>() {
            @Override
            public Groups handleResult(Directory.Groups.List request, Groups value) {
                return value;
            }
        };
    }

    private static final class Fixture {
        private final ScriptedTransport transport;
        private final Directory directory;
        private final List<Long> delays = new ArrayList<>();
        private final GoogleApiExecutor executor = new GoogleApiExecutor(new GoogleAppsConfiguration(), delays::add);

        private Fixture(Object[]... answers) {
            transport = new ScriptedTransport(answers);
            directory = new Directory.Builder(transport, GsonFactory.getDefaultInstance(),
                    request -> request.setNumberOfRetries(0))
                    .setApplicationName("failed-precondition-test").build();
        }

        private Directory.Groups.List groupsList() throws Exception {
            return directory.groups().list().setUserKey("user-id");
        }
    }

    /** Answers from a script, the last answer repeats. */
    private static final class ScriptedTransport extends MockHttpTransport {
        private final Object[][] answers;
        private int attempts;

        private ScriptedTransport(Object[][] answers) {
            this.answers = answers;
        }

        @Override
        public MockLowLevelHttpRequest buildRequest(String method, String url) {
            final Object[] answer = answers[Math.min(attempts++, answers.length - 1)];
            return new MockLowLevelHttpRequest(url) {
                @Override
                public LowLevelHttpResponse execute() {
                    return new MockLowLevelHttpResponse().setStatusCode((Integer) answer[0])
                            .setContentType("application/json; charset=UTF-8").setContent((String) answer[1]);
                }
            };
        }
    }
}
