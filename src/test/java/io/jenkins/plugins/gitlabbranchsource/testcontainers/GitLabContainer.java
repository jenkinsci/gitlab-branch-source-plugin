package io.jenkins.plugins.gitlabbranchsource.testcontainers;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.domains.Domain;
import io.jenkins.plugins.gitlabserverconfig.credentials.PersonalAccessTokenImpl;
import io.jenkins.plugins.gitlabserverconfig.servers.GitLabServer;
import io.jenkins.plugins.gitlabserverconfig.servers.GitLabServers;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Predicate;
import org.gitlab4j.api.GitLabApi;
import org.gitlab4j.api.GitLabApiException;
import org.gitlab4j.api.models.Commit;
import org.gitlab4j.api.models.CommitAction;
import org.gitlab4j.api.models.CommitPayload;
import org.gitlab4j.api.models.ImportStatus;
import org.gitlab4j.api.models.MergeRequest;
import org.gitlab4j.api.models.MergeRequestParams;
import org.gitlab4j.api.models.Project;
import org.gitlab4j.api.models.User;
import org.gitlab4j.api.models.Visibility;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * Reusable Testcontainers wrapper around the preconfigured {@code gitlab-ce-warm} image for
 * end-to-end GitLab integration tests.
 *
 * <p>The image can be overridden via the {@code gitlab.test.image} system property or the
 * {@code GITLAB_TEST_IMAGE} environment variable (useful for testing against locally built images
 * or pinning a specific digest).
 */
public class GitLabContainer extends GenericContainer<GitLabContainer> {

    public static final String DEFAULT_IMAGE =
            "ghcr.io/jetersen/gitlab-ce-warm:19.7.0-ce.0@sha256:7bf2d1a322df0ca2bc805bffa9e2bd688b5fafe8308796c83f48f1fb9ab4880d";

    public static final String DEFAULT_ROOT_TOKEN = "glpat-gitlab-ce-warm-root-token";

    public static final int HTTP_PORT = 8181;

    private static final long SHM_SIZE_BYTES = 256L * 1024L * 1024L;

    private final String rootToken;

    public GitLabContainer() {
        this(resolveImageName(), resolveRootToken());
    }

    public GitLabContainer(String dockerImageName) {
        this(DockerImageName.parse(dockerImageName), resolveRootToken());
    }

    public GitLabContainer(DockerImageName dockerImageName, String rootToken) {
        super(dockerImageName);
        this.rootToken = rootToken;
        withExposedPorts(HTTP_PORT);
        withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withShmSize(SHM_SIZE_BYTES));
        waitingFor(Wait.forHealthcheck().withStartupTimeout(Duration.ofMinutes(3)));
    }

    /**
     * Enables GitLab Sidekiq background workers (required for MR pipeline creation,
     * {@code UpdateHeadPipelineWorker}, and MR merges).
     */
    public GitLabContainer withSidekiqEnabled() {
        return withEnv("GITLAB_ENABLED_SERVICES", "sidekiq");
    }

    /**
     * Leaves the space-separated list of runit services stopped at container start.
     */
    public GitLabContainer withDisabledServices(String services) {
        return withEnv("GITLAB_DISABLED_SERVICES", services);
    }

    public String getBaseUrl() {
        return "http://" + getHost() + ":" + getMappedPort(HTTP_PORT);
    }

    public String getRootToken() {
        return rootToken;
    }

    public GitLabApi createApi() {
        return new GitLabApi(getBaseUrl(), rootToken);
    }

    /**
     * Creates a {@link GitLabApi} client authenticated as {@code username} using the root token's
     * {@code sudo} scope.
     */
    public GitLabApi createApiForUser(String username) throws GitLabApiException {
        GitLabApi api = createApi();
        api.sudo(username);
        return api;
    }

    /**
     * Registers a {@link PersonalAccessTokenImpl} and {@link GitLabServer} pointing at this
     * container in the running Jenkins instance.
     */
    public GitLabServer registerInJenkins(String serverName, String credentialsId) throws IOException {
        PersonalAccessTokenImpl token =
                new PersonalAccessTokenImpl(CredentialsScope.GLOBAL, credentialsId, "Testcontainers GitLab token");
        token.setToken(rootToken);
        SystemCredentialsProvider.getInstance()
                .getDomainCredentialsMap()
                .computeIfAbsent(Domain.global(), ignored -> new ArrayList<>())
                .add(token);
        SystemCredentialsProvider.getInstance().save();

        GitLabServer server = new GitLabServer(getBaseUrl(), serverName, credentialsId);
        GitLabServers.get().addServer(server);
        return server;
    }

    public Project createProject(
            GitLabApi api, String name, Visibility visibility, boolean onlyAllowMergeIfPipelineSucceeds)
            throws GitLabApiException {
        Project spec = new Project()
                .withName(name)
                .withPath(name)
                .withDefaultBranch("main")
                .withInitializeWithReadme(true)
                .withVisibility(visibility)
                .withOnlyAllowMergeIfPipelineSucceeds(onlyAllowMergeIfPipelineSucceeds);
        return api.getProjectApi().createProject(spec);
    }

    public User createUser(GitLabApi api, String username) throws GitLabApiException {
        User spec = new User()
                .withUsername(username)
                .withEmail(username + "@example.com")
                .withName(username)
                .withSkipConfirmation(true);
        return api.getUserApi().createUser(spec, "Zx9-kLm2-Pq7v-T4wR", false);
    }

    public Commit createBranchWithFiles(
            GitLabApi api,
            Object projectIdOrPath,
            String branch,
            String startBranch,
            String commitMessage,
            Map<String, String> files)
            throws GitLabApiException {
        List<CommitAction> actions = new ArrayList<>(files.size());
        for (Map.Entry<String, String> entry : files.entrySet()) {
            actions.add(new CommitAction()
                    .withAction(CommitAction.Action.CREATE)
                    .withFilePath(entry.getKey())
                    .withContent(entry.getValue()));
        }
        CommitPayload payload = new CommitPayload()
                .withBranch(branch)
                .withStartBranch(startBranch)
                .withCommitMessage(commitMessage)
                .withActions(actions);
        return api.getCommitsApi().createCommit(projectIdOrPath, payload);
    }

    public MergeRequest createMergeRequest(
            GitLabApi api,
            Object sourceProjectIdOrPath,
            String sourceBranch,
            String targetBranch,
            Long targetProjectId,
            String title)
            throws GitLabApiException {
        MergeRequestParams params = new MergeRequestParams()
                .withSourceBranch(sourceBranch)
                .withTargetBranch(targetBranch)
                .withTitle(title);
        if (targetProjectId != null) {
            params.withTargetProjectId(targetProjectId);
        }
        return api.getMergeRequestApi().createMergeRequest(sourceProjectIdOrPath, params);
    }

    public Project forkProjectAndWait(
            GitLabApi userApi, Object sourceProjectId, Visibility visibility, Duration timeout) throws Exception {
        String namespace = userApi.getUserApi().getCurrentUser().getUsername();
        Project forked = userApi.getProjectApi().forkProject(sourceProjectId, namespace);
        Project ready = awaitCondition(
                timeout,
                () -> userApi.getProjectApi().getProject(forked.getId()),
                project -> project != null && project.getImportStatus() == ImportStatus.Status.FINISHED,
                "fork " + forked.getId() + " to finish importing");
        if (visibility != null && ready.getVisibility() != visibility) {
            ready.setVisibility(visibility);
            ready = userApi.getProjectApi().updateProject(ready);
        }
        return ready;
    }

    public static <T> T awaitCondition(
            Duration timeout, Callable<T> supplier, Predicate<T> predicate, String description) throws Exception {
        Instant deadline = Instant.now().plus(timeout);
        T lastValue = null;
        Exception lastError = null;
        while (Instant.now().isBefore(deadline)) {
            try {
                lastValue = supplier.call();
                lastError = null;
                if (predicate.test(lastValue)) {
                    return lastValue;
                }
            } catch (Exception e) {
                lastError = e;
            }
            Thread.sleep(250);
        }
        if (lastError != null) {
            throw new AssertionError("Timed out waiting for " + description, lastError);
        }
        throw new AssertionError("Timed out waiting for " + description + "; last value was: " + lastValue);
    }

    private static DockerImageName resolveImageName() {
        String configured = System.getProperty("gitlab.test.image");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("GITLAB_TEST_IMAGE");
        }
        if (configured == null || configured.isBlank()) {
            configured = DEFAULT_IMAGE;
        }
        return DockerImageName.parse(configured);
    }

    private static String resolveRootToken() {
        String configured = System.getProperty("gitlab.test.token");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("GITLAB_TEST_TOKEN");
        }
        return (configured == null || configured.isBlank()) ? DEFAULT_ROOT_TOKEN : configured;
    }
}
