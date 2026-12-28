package io.jenkins.plugins.gitlabbranchsource.helpers;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import hudson.EnvVars;
import hudson.model.Result;
import hudson.model.Run;
import hudson.scm.NullSCM;
import hudson.util.StreamTaskListener;
import io.jenkins.plugins.gitlabbranchsource.BranchSCMHead;
import io.jenkins.plugins.gitlabbranchsource.BranchSCMRevision;
import io.jenkins.plugins.gitlabbranchsource.GitLabSCMSource;
import io.jenkins.plugins.gitlabbranchsource.GitLabSCMSourceBuilder;
import io.jenkins.plugins.gitlabbranchsource.MergeRequestSCMHead;
import io.jenkins.plugins.gitlabbranchsource.MergeRequestSCMRevision;
import io.jenkins.plugins.gitlabbranchsource.testcontainers.GitLabContainer;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import jenkins.branch.Branch;
import jenkins.branch.BranchSource;
import jenkins.scm.api.SCMRevisionAction;
import jenkins.scm.api.mixin.ChangeRequestCheckoutStrategy;
import org.gitlab4j.api.Constants;
import org.gitlab4j.api.GitLabApi;
import org.gitlab4j.api.models.AccessLevel;
import org.gitlab4j.api.models.Commit;
import org.gitlab4j.api.models.CommitStatus;
import org.gitlab4j.api.models.CommitStatusFilter;
import org.gitlab4j.api.models.MergeRequest;
import org.gitlab4j.api.models.Pipeline;
import org.gitlab4j.api.models.PipelineFilter;
import org.gitlab4j.api.models.PipelineStatus;
import org.gitlab4j.api.models.Project;
import org.gitlab4j.api.models.User;
import org.gitlab4j.api.models.Visibility;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.mockito.Mockito;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * End-to-end integration tests for {@link GitLabPipelineStatusNotifier} against a real GitLab CE
 * container with Sidekiq enabled.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisabledOnOs(OS.WINDOWS)
class GitLabPipelineStatusNotifierIntegrationTest {

    private static final Duration POLL_TIMEOUT = Duration.ofSeconds(60);

    private static final String MR_EVENT_CI_YML = "workflow:\n"
            + "  rules:\n"
            + "    - if: '$CI_PIPELINE_SOURCE == \"merge_request_event\"'\n"
            + "build:\n"
            + "  script:\n"
            + "    - echo ok\n";

    private static final String PUSH_ONLY_CI_YML = "workflow:\n"
            + "  rules:\n"
            + "    - if: '$CI_PIPELINE_SOURCE == \"push\"'\n"
            + "build:\n"
            + "  script:\n"
            + "    - echo ok\n";

    private static final AtomicInteger COUNTER = new AtomicInteger();

    @Container
    static final GitLabContainer GITLAB = new GitLabContainer().withSidekiqEnabled();

    private static GitLabApi rootApi;

    @BeforeAll
    static void initApi() {
        rootApi = GITLAB.createApi();
    }

    @Test
    void sameProjectNoCiMrAllowsMergeAndHandlesSameShaRebuild() throws Exception {
        Project project = GITLAB.createProject(rootApi, unique("noci"), Visibility.PRIVATE, true);
        Commit commit = GITLAB.createBranchWithFiles(
                rootApi, project.getId(), "feat-noci", "main", "add file", Map.of("hello.txt", "world\n"));
        MergeRequest mr = GITLAB.createMergeRequest(rootApi, project.getId(), "feat-noci", "main", null, "No-CI MR");
        MergeRequestSCMRevision revision = mrRevision(
                mr.getIid(),
                project.getPathWithNamespace(),
                "feat-noci",
                commit.getId(),
                ChangeRequestCheckoutStrategy.HEAD);
        String jobUrl = "https://jenkins.example/job/" + project.getPath() + "/job/MR-" + mr.getIid() + "/";

        sendLifecycle(
                rootApi, project.getPathWithNamespace(), commit.getId(), revision, "jenkinsci/mr-head", jobUrl, 1);

        MergeRequest updated = awaitMergeStatus(rootApi, project.getId(), mr.getIid(), "mergeable");
        assertThat(updated.getHeadPipeline(), notNullValue());
        assertThat(updated.getHeadPipeline().getSource(), is("external"));
        assertThat(updated.getHeadPipeline().getRef(), is("feat-noci"));
        assertThat(updated.getHeadPipeline().getStatus(), is(PipelineStatus.SUCCESS));

        Long pipelineId = updated.getHeadPipeline().getId();
        List<Pipeline> mrPipelines =
                rootApi.getMergeRequestApi().getMergeRequestPipelines(project.getId(), mr.getIid());
        assertThat(
                mrPipelines.stream()
                        .filter(p -> commit.getId().equals(p.getSha()))
                        .toList(),
                hasSize(1));

        // Rebuild on the same SHA: FAILED blocks merge (ci_must_pass), then SUCCESS unblocks on the same pipeline.
        GitLabPipelineStatusNotifier.sendCommitStatus(
                rootApi,
                project.getPathWithNamespace(),
                commit.getId(),
                Constants.CommitBuildState.FAILED,
                commitStatus("jenkinsci/mr-head", jobUrl + "2/", "failed"),
                revision,
                jobUrl);
        MergeRequest failedMr = awaitMergeStatus(rootApi, project.getId(), mr.getIid(), "ci_must_pass");
        assertThat(failedMr.getHeadPipeline().getId(), is(pipelineId));

        GitLabPipelineStatusNotifier.sendCommitStatus(
                rootApi,
                project.getPathWithNamespace(),
                commit.getId(),
                Constants.CommitBuildState.SUCCESS,
                commitStatus("jenkinsci/mr-head", jobUrl + "3/", "passed"),
                revision,
                jobUrl);
        MergeRequest recoveredMr = awaitMergeStatus(rootApi, project.getId(), mr.getIid(), "mergeable");
        assertThat(recoveredMr.getHeadPipeline().getId(), is(pipelineId));
        assertThat(GitLabPipelineStatusNotifier.activeStatusLockCount(), is(0));
    }

    @Test
    void sameProjectMrWithMergeRequestEventCiAttachesToMrPipeline() throws Exception {
        Project project = GITLAB.createProject(rootApi, unique("mr-ci"), Visibility.PRIVATE, true);
        Commit commit = GITLAB.createBranchWithFiles(
                rootApi, project.getId(), "feat-mr-ci", "main", "add mr ci", Map.of(".gitlab-ci.yml", MR_EVENT_CI_YML));
        MergeRequest mr = GITLAB.createMergeRequest(rootApi, project.getId(), "feat-mr-ci", "main", null, "MR CI");

        Pipeline mrPipeline =
                awaitMrPipeline(rootApi, project.getId(), mr.getIid(), commit.getId(), "merge_request_event");
        String expectedRef = "refs/merge-requests/" + mr.getIid() + "/head";
        assertThat(mrPipeline.getRef(), is(expectedRef));

        MergeRequestSCMRevision revision = mrRevision(
                mr.getIid(),
                project.getPathWithNamespace(),
                "feat-mr-ci",
                commit.getId(),
                ChangeRequestCheckoutStrategy.HEAD);
        String jobUrl = "https://jenkins.example/job/" + project.getPath() + "/job/MR-" + mr.getIid() + "/";

        sendLifecycle(
                rootApi, project.getPathWithNamespace(), commit.getId(), revision, "jenkinsci/mr-head", jobUrl, 1);

        List<Pipeline> shaPipelines = pipelinesForSha(rootApi, project.getId(), commit.getId());
        assertThat(shaPipelines, is(not(empty())));
        assertThat(shaPipelines, everyItem(hasProperty("source", is("merge_request_event"))));

        Long highestMrPipelineId =
                shaPipelines.stream().map(Pipeline::getId).max(Long::compareTo).orElseThrow();
        CommitStatus latest =
                latestCommitStatus(rootApi, project.getId(), commit.getId(), expectedRef, "jenkinsci/mr-head");
        assertThat(latest, notNullValue());
        assertThat(latest.getPipelineId(), is(highestMrPipelineId));
        assertThat(latest.getStatus(), is("success"));
    }

    @Test
    void sameProjectMrTimingRaceReconcilesSupersededFallbackPipeline() throws Exception {
        Project project = GITLAB.createProject(rootApi, unique("mr-race"), Visibility.PRIVATE, true);
        Commit commit = GITLAB.createBranchWithFiles(
                rootApi, project.getId(), "feat-race", "main", "add mr ci", Map.of(".gitlab-ci.yml", MR_EVENT_CI_YML));
        String jobUrl = "https://jenkins.example/job/" + project.getPath() + "/job/MR-1/";

        // Simulate PENDING arriving via the source-branch fallback before GitLab's Sidekiq worker creates
        // the merge_request_event pipeline for the MR.
        CommitStatus earlyPending = commitStatus("jenkinsci/mr-head", jobUrl, "queued");
        earlyPending.setRef("feat-race");
        CommitStatus createdFallback = rootApi.getCommitsApi()
                .addCommitStatus(project.getId(), commit.getId(), Constants.CommitBuildState.PENDING, earlyPending);
        Long fallbackPipelineId = createdFallback.getPipelineId();
        assertThat(fallbackPipelineId, notNullValue());

        MergeRequest mr = GITLAB.createMergeRequest(rootApi, project.getId(), "feat-race", "main", null, "Race MR");
        Pipeline mrPipeline =
                awaitMrPipeline(rootApi, project.getId(), mr.getIid(), commit.getId(), "merge_request_event");
        assertThat(mrPipeline.getId(), is(not(fallbackPipelineId)));

        MergeRequestSCMRevision revision = mrRevision(
                mr.getIid(),
                project.getPathWithNamespace(),
                "feat-race",
                commit.getId(),
                ChangeRequestCheckoutStrategy.HEAD);

        // RUNNING and SUCCESS should attach to the merge_request_event pipeline and reconcile the
        // superseded pending status on the fallback branch pipeline.
        GitLabPipelineStatusNotifier.sendCommitStatus(
                rootApi,
                project.getPathWithNamespace(),
                commit.getId(),
                Constants.CommitBuildState.RUNNING,
                commitStatus("jenkinsci/mr-head", jobUrl + "1/", "running"),
                revision,
                jobUrl);
        GitLabPipelineStatusNotifier.sendCommitStatus(
                rootApi,
                project.getPathWithNamespace(),
                commit.getId(),
                Constants.CommitBuildState.SUCCESS,
                commitStatus("jenkinsci/mr-head", jobUrl + "1/", "passed"),
                revision,
                jobUrl);

        CommitStatus mrStatus = latestCommitStatus(
                rootApi,
                project.getId(),
                commit.getId(),
                "refs/merge-requests/" + mr.getIid() + "/head",
                "jenkinsci/mr-head");
        assertThat(mrStatus, notNullValue());
        assertThat(mrStatus.getPipelineId(), is(mrPipeline.getId()));
        assertThat(mrStatus.getStatus(), is("success"));

        CommitStatus fallbackStatus =
                latestCommitStatus(rootApi, project.getId(), commit.getId(), "feat-race", "jenkinsci/mr-head");
        assertThat(fallbackStatus, notNullValue());
        assertThat(fallbackStatus.getPipelineId(), is(fallbackPipelineId));
        assertThat(fallbackStatus.getStatus(), is("canceled"));
    }

    @Test
    void sameProjectMrWithBranchOnlyPushCiAttachesToPushPipeline() throws Exception {
        Project project = GITLAB.createProject(rootApi, unique("push-ci"), Visibility.PRIVATE, true);
        Commit commit = GITLAB.createBranchWithFiles(
                rootApi,
                project.getId(),
                "feat-push-ci",
                "main",
                "add push ci",
                Map.of(".gitlab-ci.yml", PUSH_ONLY_CI_YML));

        Pipeline pushPipeline = GitLabContainer.awaitCondition(
                POLL_TIMEOUT,
                () -> pipelinesForSha(rootApi, project.getId(), commit.getId()).stream()
                        .filter(p -> "push".equals(p.getSource()))
                        .findFirst()
                        .orElse(null),
                p -> p != null,
                "push pipeline for " + commit.getId());

        MergeRequest mr =
                GITLAB.createMergeRequest(rootApi, project.getId(), "feat-push-ci", "main", null, "Push CI MR");
        awaitMrPipeline(rootApi, project.getId(), mr.getIid(), commit.getId(), "push");

        MergeRequestSCMRevision revision = mrRevision(
                mr.getIid(),
                project.getPathWithNamespace(),
                "feat-push-ci",
                commit.getId(),
                ChangeRequestCheckoutStrategy.HEAD);
        String jobUrl = "https://jenkins.example/job/" + project.getPath() + "/job/MR-" + mr.getIid() + "/";

        sendLifecycle(
                rootApi, project.getPathWithNamespace(), commit.getId(), revision, "jenkinsci/mr-head", jobUrl, 1);

        List<Pipeline> shaPipelines = pipelinesForSha(rootApi, project.getId(), commit.getId());
        assertThat(shaPipelines, hasSize(1));
        assertThat(shaPipelines.get(0).getId(), is(pushPipeline.getId()));

        CommitStatus latest =
                latestCommitStatus(rootApi, project.getId(), commit.getId(), "feat-push-ci", "jenkinsci/mr-head");
        assertThat(latest, notNullValue());
        assertThat(latest.getPipelineId(), is(pushPipeline.getId()));
        assertThat(latest.getStatus(), is("success"));
    }

    @Test
    void publicForkNoCiMrUpdatesForkPipelineAndAllowsMerge() throws Exception {
        Project target = GITLAB.createProject(rootApi, unique("pub-fork-target"), Visibility.PUBLIC, true);
        User contributor = GITLAB.createUser(rootApi, unique("pubuser"));
        GitLabApi contributorApi = GITLAB.createApiForUser(contributor.getUsername());
        Project fork = GITLAB.forkProjectAndWait(contributorApi, target.getId(), Visibility.PUBLIC, POLL_TIMEOUT);

        Commit commit = GITLAB.createBranchWithFiles(
                contributorApi, fork.getId(), "fork-pub-noci", "main", "fork change", Map.of("fork.txt", "public\n"));
        MergeRequest mr = GITLAB.createMergeRequest(
                contributorApi, fork.getId(), "fork-pub-noci", "main", target.getId(), "Public Fork No-CI MR");
        MergeRequestSCMRevision revision = mrRevision(
                mr.getIid(),
                fork.getPathWithNamespace(),
                "fork-pub-noci",
                commit.getId(),
                ChangeRequestCheckoutStrategy.HEAD);
        String jobUrl = "https://jenkins.example/job/" + target.getPath() + "/job/MR-" + mr.getIid() + "/";

        sendLifecycle(rootApi, target.getPathWithNamespace(), commit.getId(), revision, "jenkinsci/mr-head", jobUrl, 1);

        MergeRequest updated = awaitMergeStatus(rootApi, target.getId(), mr.getIid(), "mergeable");
        assertThat(updated.getHeadPipeline(), notNullValue());
        assertThat(updated.getHeadPipeline().getProjectId(), is(fork.getId()));
        assertThat(updated.getHeadPipeline().getStatus(), is(PipelineStatus.SUCCESS));
    }

    @Test
    void privateForkNoCiMrUpdatesPrivateForkPipelineAndAllowsMerge() throws Exception {
        Project target = GITLAB.createProject(rootApi, unique("priv-fork-target"), Visibility.PUBLIC, true);
        User contributor = GITLAB.createUser(rootApi, unique("privuser"));
        GitLabApi contributorApi = GITLAB.createApiForUser(contributor.getUsername());
        Project fork = GITLAB.forkProjectAndWait(contributorApi, target.getId(), Visibility.PRIVATE, POLL_TIMEOUT);

        Commit commit = GITLAB.createBranchWithFiles(
                contributorApi,
                fork.getId(),
                "fork-priv-noci",
                "main",
                "private fork change",
                Map.of("fork.txt", "private\n"));
        MergeRequest mr = GITLAB.createMergeRequest(
                contributorApi, fork.getId(), "fork-priv-noci", "main", target.getId(), "Private Fork No-CI MR");
        MergeRequestSCMRevision revision = mrRevision(
                mr.getIid(),
                fork.getPathWithNamespace(),
                "fork-priv-noci",
                commit.getId(),
                ChangeRequestCheckoutStrategy.HEAD);
        String jobUrl = "https://jenkins.example/job/" + target.getPath() + "/job/MR-" + mr.getIid() + "/";

        sendLifecycle(rootApi, target.getPathWithNamespace(), commit.getId(), revision, "jenkinsci/mr-head", jobUrl, 1);

        MergeRequest updated = awaitMergeStatus(rootApi, target.getId(), mr.getIid(), "mergeable");
        assertThat(updated.getHeadPipeline(), notNullValue());
        assertThat(updated.getHeadPipeline().getProjectId(), is(fork.getId()));
        assertThat(updated.getHeadPipeline().getStatus(), is(PipelineStatus.SUCCESS));
    }

    @Test
    void memberForkWithMergeRequestEventCiAttachesToTargetProjectPipeline() throws Exception {
        Project target = GITLAB.createProject(rootApi, unique("mem-fork-ci"), Visibility.PUBLIC, true);
        User member = GITLAB.createUser(rootApi, unique("member"));
        rootApi.getProjectApi().addMember(target.getId(), member.getId(), AccessLevel.DEVELOPER);
        GitLabApi memberApi = GITLAB.createApiForUser(member.getUsername());
        Project fork = GITLAB.forkProjectAndWait(memberApi, target.getId(), Visibility.PUBLIC, POLL_TIMEOUT);

        Commit commit = GITLAB.createBranchWithFiles(
                memberApi,
                fork.getId(),
                "fork-member-ci",
                "main",
                "member fork ci",
                Map.of(".gitlab-ci.yml", MR_EVENT_CI_YML));
        MergeRequest mr = GITLAB.createMergeRequest(
                memberApi, fork.getId(), "fork-member-ci", "main", target.getId(), "Member Fork CI MR");

        Pipeline mrPipeline =
                awaitMrPipeline(rootApi, target.getId(), mr.getIid(), commit.getId(), "merge_request_event");
        assertThat(mrPipeline.getProjectId(), is(target.getId()));
        assertThat(mrPipeline.getRef(), is("refs/merge-requests/" + mr.getIid() + "/head"));

        MergeRequestSCMRevision revision = mrRevision(
                mr.getIid(),
                fork.getPathWithNamespace(),
                "fork-member-ci",
                commit.getId(),
                ChangeRequestCheckoutStrategy.HEAD);
        String jobUrl = "https://jenkins.example/job/" + target.getPath() + "/job/MR-" + mr.getIid() + "/";

        sendLifecycle(rootApi, target.getPathWithNamespace(), commit.getId(), revision, "jenkinsci/mr-head", jobUrl, 1);

        List<Pipeline> targetShaPipelines = pipelinesForSha(rootApi, target.getId(), commit.getId());
        assertThat(targetShaPipelines, is(not(empty())));
        assertThat(targetShaPipelines, everyItem(hasProperty("source", is("merge_request_event"))));
        assertThat(pipelinesForSha(rootApi, fork.getId(), commit.getId()), hasSize(0));

        Long highestTargetPipelineId = targetShaPipelines.stream()
                .map(Pipeline::getId)
                .max(Long::compareTo)
                .orElseThrow();
        CommitStatus latest =
                latestCommitStatus(rootApi, target.getId(), commit.getId(), mrPipeline.getRef(), "jenkinsci/mr-head");
        assertThat(latest, notNullValue());
        assertThat(latest.getPipelineId(), is(highestTargetPipelineId));
        assertThat(latest.getStatus(), is("success"));
    }

    @Test
    void nonMemberForkWithMergeRequestEventCiAttachesToForkProjectPipeline() throws Exception {
        Project target = GITLAB.createProject(rootApi, unique("out-fork-ci"), Visibility.PUBLIC, true);
        User outsider = GITLAB.createUser(rootApi, unique("outsider"));
        GitLabApi outsiderApi = GITLAB.createApiForUser(outsider.getUsername());
        Project fork = GITLAB.forkProjectAndWait(outsiderApi, target.getId(), Visibility.PUBLIC, POLL_TIMEOUT);

        Commit commit = GITLAB.createBranchWithFiles(
                outsiderApi,
                fork.getId(),
                "fork-outsider-ci",
                "main",
                "outsider fork ci",
                Map.of(".gitlab-ci.yml", MR_EVENT_CI_YML));
        MergeRequest mr = GITLAB.createMergeRequest(
                outsiderApi, fork.getId(), "fork-outsider-ci", "main", target.getId(), "Non-member Fork CI MR");

        Pipeline mrPipeline =
                awaitMrPipeline(rootApi, target.getId(), mr.getIid(), commit.getId(), "merge_request_event");
        assertThat(mrPipeline.getProjectId(), is(fork.getId()));

        MergeRequestSCMRevision revision = mrRevision(
                mr.getIid(),
                fork.getPathWithNamespace(),
                "fork-outsider-ci",
                commit.getId(),
                ChangeRequestCheckoutStrategy.HEAD);
        String jobUrl = "https://jenkins.example/job/" + target.getPath() + "/job/MR-" + mr.getIid() + "/";

        sendLifecycle(rootApi, target.getPathWithNamespace(), commit.getId(), revision, "jenkinsci/mr-head", jobUrl, 1);

        assertThat(pipelinesForSha(rootApi, target.getId(), commit.getId()), hasSize(0));
        List<Pipeline> forkShaPipelines = pipelinesForSha(rootApi, fork.getId(), commit.getId());
        assertThat(forkShaPipelines, is(not(empty())));
        assertThat(forkShaPipelines, everyItem(hasProperty("source", is("merge_request_event"))));

        Long highestForkPipelineId = forkShaPipelines.stream()
                .map(Pipeline::getId)
                .max(Long::compareTo)
                .orElseThrow();
        CommitStatus latest =
                latestCommitStatus(rootApi, fork.getId(), commit.getId(), mrPipeline.getRef(), "jenkinsci/mr-head");
        assertThat(latest, notNullValue());
        assertThat(latest.getPipelineId(), is(highestForkPipelineId));
        assertThat(latest.getStatus(), is("success"));
    }

    @Test
    @WithJenkins
    void jenkinsNotifierSendsStatusThroughRegisteredGitLabServer(JenkinsRule j) throws Exception {
        String serverName = unique("gitlab-it");
        String credentialsId = unique("gitlab-it-creds");
        GITLAB.registerInJenkins(serverName, credentialsId);

        Project project = GITLAB.createProject(rootApi, unique("jenkins-e2e"), Visibility.PRIVATE, true);
        Commit commit = GITLAB.createBranchWithFiles(
                rootApi, project.getId(), "feat-jenkins", "main", "jenkins e2e", Map.of("jenkins.txt", "ok\n"));
        MergeRequest mr =
                GITLAB.createMergeRequest(rootApi, project.getId(), "feat-jenkins", "main", null, "Jenkins E2E MR");

        WorkflowMultiBranchProject mbp = j.createProject(WorkflowMultiBranchProject.class, unique("mbp"));
        GitLabSCMSource source = new GitLabSCMSourceBuilder(
                        "gitlab-source",
                        serverName,
                        credentialsId,
                        "root",
                        project.getPathWithNamespace(),
                        project.getPath())
                .build();
        mbp.getSourcesList().add(new BranchSource(source));

        MergeRequestSCMRevision revision = mrRevision(
                mr.getIid(),
                project.getPathWithNamespace(),
                "feat-jenkins",
                commit.getId(),
                ChangeRequestCheckoutStrategy.HEAD);
        Branch branch = new Branch("gitlab-source", revision.getHead(), new NullSCM(), Collections.emptyList());
        WorkflowJob job = mbp.getProjectFactory().newInstance(branch);

        Run<?, ?> run = Mockito.mock(Run.class);
        Mockito.doReturn(job).when(run).getParent();
        Mockito.doReturn(Result.SUCCESS).when(run).getResult();
        Mockito.doReturn(job.getFullDisplayName() + " #1").when(run).getFullDisplayName();
        Mockito.doReturn("job/mbp/job/MR-1/1/").when(run).getUrl();
        Mockito.doReturn(new EnvVars()).when(run).getEnvironment(Mockito.any());
        Mockito.doReturn(Collections.singletonList(new SCMRevisionAction(source, revision)))
                .when(run)
                .getActions(SCMRevisionAction.class);

        ByteArrayOutputStream console = new ByteArrayOutputStream();
        GitLabPipelineStatusNotifier.sendNotifications(
                run, new StreamTaskListener(console, StandardCharsets.UTF_8), true);

        MergeRequest updated = awaitMergeStatus(rootApi, project.getId(), mr.getIid(), "mergeable");
        assertThat(updated.getHeadPipeline(), notNullValue());
        assertThat(updated.getHeadPipeline().getStatus(), is(PipelineStatus.SUCCESS));
    }

    @Test
    void concurrentStatusUpdatesAttachToSinglePipelineWithoutErrors() throws Exception {
        verifyConcurrentUpdates(false);
        verifyConcurrentUpdates(true);
        assertThat(GitLabPipelineStatusNotifier.activeStatusLockCount(), is(0));
    }

    private void verifyConcurrentUpdates(boolean withMrCi) throws Exception {
        Project project =
                GITLAB.createProject(rootApi, unique(withMrCi ? "conc-ci" : "conc-noci"), Visibility.PRIVATE, true);
        Map<String, String> files =
                withMrCi ? Map.of(".gitlab-ci.yml", MR_EVENT_CI_YML) : Map.of("conc.txt", "concurrent\n");
        Commit commit = GITLAB.createBranchWithFiles(rootApi, project.getId(), "feat-conc", "main", "conc", files);
        MergeRequest mr =
                GITLAB.createMergeRequest(rootApi, project.getId(), "feat-conc", "main", null, "Concurrent MR");

        String expectedRef = "feat-conc";
        if (withMrCi) {
            Pipeline mrPipeline =
                    awaitMrPipeline(rootApi, project.getId(), mr.getIid(), commit.getId(), "merge_request_event");
            expectedRef = mrPipeline.getRef();
        }

        MergeRequestSCMRevision headRev = mrRevision(
                mr.getIid(),
                project.getPathWithNamespace(),
                "feat-conc",
                commit.getId(),
                ChangeRequestCheckoutStrategy.HEAD);
        MergeRequestSCMRevision mergeRev = mrRevision(
                mr.getIid(),
                project.getPathWithNamespace(),
                "feat-conc",
                commit.getId(),
                ChangeRequestCheckoutStrategy.MERGE);

        String headJobUrl = "https://jenkins.example/job/" + project.getPath() + "/job/MR-" + mr.getIid() + "-head/";
        String mergeJobUrl = "https://jenkins.example/job/" + project.getPath() + "/job/MR-" + mr.getIid() + "-merge/";

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch startGate = new CountDownLatch(1);
        try {
            Future<Void> headFuture = pool.submit(() -> {
                startGate.await(5, TimeUnit.SECONDS);
                sendLifecycle(
                        GITLAB.createApi(),
                        project.getPathWithNamespace(),
                        commit.getId(),
                        headRev,
                        "jenkinsci/mr-head",
                        headJobUrl,
                        1);
                return null;
            });
            Future<Void> mergeFuture = pool.submit(() -> {
                startGate.await(5, TimeUnit.SECONDS);
                sendLifecycle(
                        GITLAB.createApi(),
                        project.getPathWithNamespace(),
                        commit.getId(),
                        mergeRev,
                        "jenkinsci/mr-merge",
                        mergeJobUrl,
                        1);
                return null;
            });
            startGate.countDown();
            headFuture.get(60, TimeUnit.SECONDS);
            mergeFuture.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        List<Pipeline> shaPipelines = pipelinesForSha(rootApi, project.getId(), commit.getId());
        Long pipelineId;
        if (withMrCi) {
            assertThat(shaPipelines, is(not(empty())));
            assertThat(shaPipelines, everyItem(hasProperty("source", is("merge_request_event"))));
            pipelineId = shaPipelines.stream()
                    .map(Pipeline::getId)
                    .max(Long::compareTo)
                    .orElseThrow();
        } else {
            assertThat(shaPipelines, hasSize(1));
            pipelineId = shaPipelines.get(0).getId();
        }

        CommitStatus headStatus =
                latestCommitStatus(rootApi, project.getId(), commit.getId(), expectedRef, "jenkinsci/mr-head");
        CommitStatus mergeStatus =
                latestCommitStatus(rootApi, project.getId(), commit.getId(), expectedRef, "jenkinsci/mr-merge");
        assertThat(headStatus, notNullValue());
        assertThat(mergeStatus, notNullValue());
        assertThat(headStatus.getPipelineId(), equalTo(pipelineId));
        assertThat(mergeStatus.getPipelineId(), equalTo(pipelineId));
        assertThat(headStatus.getStatus(), is("success"));
        assertThat(mergeStatus.getStatus(), is("success"));

        if (!withMrCi) {
            MergeRequest updated = awaitMergeStatus(rootApi, project.getId(), mr.getIid(), "mergeable");
            assertThat(updated.getHeadPipeline().getId(), equalTo(pipelineId));
        }
    }

    private static void sendLifecycle(
            GitLabApi api,
            String targetProjectPath,
            String sha,
            MergeRequestSCMRevision revision,
            String statusName,
            String jobUrl,
            int buildNumber)
            throws Exception {
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api,
                targetProjectPath,
                sha,
                Constants.CommitBuildState.PENDING,
                commitStatus(statusName, jobUrl, "queued"),
                revision,
                jobUrl);
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api,
                targetProjectPath,
                sha,
                Constants.CommitBuildState.RUNNING,
                commitStatus(statusName, jobUrl + buildNumber + "/", "running"),
                revision,
                jobUrl);
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api,
                targetProjectPath,
                sha,
                Constants.CommitBuildState.SUCCESS,
                commitStatus(statusName, jobUrl + buildNumber + "/", "passed"),
                revision,
                jobUrl);
    }

    private static CommitStatus commitStatus(String name, String targetUrl, String description) {
        CommitStatus cs = new CommitStatus();
        cs.setName(name);
        cs.setTargetUrl(targetUrl);
        cs.setDescription(description);
        return cs;
    }

    private static MergeRequestSCMRevision mrRevision(
            long mrIid,
            String originProjectPath,
            String sourceBranch,
            String sourceSha,
            ChangeRequestCheckoutStrategy strategy) {
        BranchSCMHead targetHead = new BranchSCMHead("main");
        MergeRequestSCMHead head = new MergeRequestSCMHead(
                "MR-" + mrIid, mrIid, targetHead, strategy, null, null, originProjectPath, sourceBranch, null);
        return new MergeRequestSCMRevision(
                head,
                new BranchSCMRevision(targetHead, "0000000000000000000000000000000000000000"),
                new BranchSCMRevision(new BranchSCMHead(sourceBranch), sourceSha));
    }

    private static Pipeline awaitMrPipeline(
            GitLabApi api, Object projectId, long mrIid, String sha, String expectedSource) throws Exception {
        return GitLabContainer.awaitCondition(
                POLL_TIMEOUT,
                () -> api.getMergeRequestApi().getMergeRequestPipelines(projectId, mrIid).stream()
                        .filter(p -> sha.equals(p.getSha()) && expectedSource.equals(p.getSource()))
                        .findFirst()
                        .orElse(null),
                p -> p != null,
                expectedSource + " MR pipeline on !" + mrIid + " for " + sha);
    }

    private static MergeRequest awaitMergeStatus(
            GitLabApi api, Object projectId, long mrIid, String expectedDetailedMergeStatus) throws Exception {
        return GitLabContainer.awaitCondition(
                POLL_TIMEOUT,
                () -> api.getMergeRequestApi().getMergeRequest(projectId, mrIid),
                mr -> mr != null && expectedDetailedMergeStatus.equals(mr.getDetailedMergeStatus()),
                "MR !" + mrIid + " detailed_merge_status=" + expectedDetailedMergeStatus);
    }

    private static List<Pipeline> pipelinesForSha(GitLabApi api, Object projectId, String sha) throws Exception {
        return api.getPipelineApi().getPipelines(projectId, new PipelineFilter().withSha(sha));
    }

    private static CommitStatus latestCommitStatus(
            GitLabApi api, Object projectId, String sha, String ref, String statusName) throws Exception {
        CommitStatusFilter filter =
                new CommitStatusFilter().withRef(ref).withName(statusName).withAll(true);
        List<CommitStatus> statuses = api.getCommitsApi().getCommitStatuses(projectId, sha, filter);
        CommitStatus latest = null;
        for (CommitStatus cs : statuses) {
            if (latest == null || (cs.getId() != null && (latest.getId() == null || cs.getId() > latest.getId()))) {
                latest = cs;
            }
        }
        return latest;
    }

    private static String unique(String prefix) {
        return prefix + "-" + COUNTER.incrementAndGet() + "-" + (System.currentTimeMillis() % 100000);
    }
}
