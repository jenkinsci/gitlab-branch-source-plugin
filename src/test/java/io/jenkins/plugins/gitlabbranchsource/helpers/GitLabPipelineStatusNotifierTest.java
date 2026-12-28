package io.jenkins.plugins.gitlabbranchsource.helpers;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;

import io.jenkins.plugins.gitlabbranchsource.BranchSCMHead;
import io.jenkins.plugins.gitlabbranchsource.BranchSCMRevision;
import io.jenkins.plugins.gitlabbranchsource.GitLabSCMSourceContext;
import io.jenkins.plugins.gitlabbranchsource.MergeRequestSCMHead;
import io.jenkins.plugins.gitlabbranchsource.MergeRequestSCMRevision;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import jenkins.plugins.git.GitTagSCMHead;
import jenkins.plugins.git.GitTagSCMRevision;
import jenkins.scm.api.SCMRevision;
import jenkins.scm.api.mixin.ChangeRequestCheckoutStrategy;
import org.gitlab4j.api.CommitsApi;
import org.gitlab4j.api.GitLabApi;
import org.gitlab4j.api.GitLabApiException;
import org.gitlab4j.api.MergeRequestApi;
import org.gitlab4j.api.Pager;
import org.gitlab4j.api.models.CommitStatus;
import org.gitlab4j.api.models.CommitStatusFilter;
import org.gitlab4j.api.models.MergeRequest;
import org.gitlab4j.api.models.Pipeline;
import org.gitlab4j.api.models.PipelineStatus;
import org.gitlab4j.models.Constants;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

public class GitLabPipelineStatusNotifierTest {

    @Before
    public void resetTrackedStatuses() {
        GitLabPipelineStatusNotifier.clearTrackedMergeRequestStatuses();
    }

    @Test
    public void should_set_branch_status_name() {
        GitLabSCMSourceContext sourceContext = new GitLabSCMSourceContext(null, null);

        BranchSCMHead head = new BranchSCMHead("head");
        SCMRevision revision = new BranchSCMRevision(head, "hash");

        String statusName =
                GitLabPipelineStatusNotifier.getStatusName(sourceContext, null, revision, new hudson.EnvVars());

        assertThat(
                statusName,
                is(GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_PREFIX
                        + GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_DELIMITER
                        + "branch"));
    }

    @Test
    public void should_set_branch_status_name_withBuildStatusNameCustomPart() {
        GitLabSCMSourceContext sourceContext = new GitLabSCMSourceContext(null, null);
        sourceContext.withBuildStatusNameCustomPart("CUSTOM");
        sourceContext.withBuildStatusNameOverwrite(false);

        BranchSCMHead head = new BranchSCMHead("head");
        SCMRevision revision = new BranchSCMRevision(head, "hash");

        String statusName =
                GitLabPipelineStatusNotifier.getStatusName(sourceContext, null, revision, new hudson.EnvVars());

        assertThat(
                statusName,
                is(GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_PREFIX
                        + GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_DELIMITER
                        + "CUSTOM"
                        + GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_DELIMITER
                        + "branch"));
    }

    @Test
    public void should_set_branch_status_name_withIgnoreTypeInStatusName() {
        GitLabSCMSourceContext sourceContext = new GitLabSCMSourceContext(null, null);
        sourceContext.withIgnoreTypeInStatusName(true);

        BranchSCMHead head = new BranchSCMHead("head");
        SCMRevision revision = new BranchSCMRevision(head, "hash");

        String statusName =
                GitLabPipelineStatusNotifier.getStatusName(sourceContext, null, revision, new hudson.EnvVars());

        assertThat(statusName, is(GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_PREFIX));
    }

    @Test
    public void should_set_merge_request_head_status_name() {
        GitLabSCMSourceContext sourceContext = new GitLabSCMSourceContext(null, null);

        BranchSCMHead targetHead = new BranchSCMHead("target");
        MergeRequestSCMHead head = new MergeRequestSCMHead(
                "head", 0, targetHead, ChangeRequestCheckoutStrategy.HEAD, null, null, null, null, null);

        BranchSCMRevision target = new BranchSCMRevision(targetHead, "target-hash");
        BranchSCMRevision source = new BranchSCMRevision(new BranchSCMHead("source"), "source-hash");
        SCMRevision revision = new MergeRequestSCMRevision(head, target, source);

        String statusName =
                GitLabPipelineStatusNotifier.getStatusName(sourceContext, "head", revision, new hudson.EnvVars());

        assertThat(
                statusName,
                is(GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_PREFIX
                        + GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_DELIMITER
                        + "mr-head"));
    }

    @Test
    public void should_set_merge_request_merge_status_name() {
        GitLabSCMSourceContext sourceContext = new GitLabSCMSourceContext(null, null);

        BranchSCMHead targetHead = new BranchSCMHead("target");
        MergeRequestSCMHead head = new MergeRequestSCMHead(
                "head", 0, targetHead, ChangeRequestCheckoutStrategy.MERGE, null, null, null, null, null);

        BranchSCMRevision target = new BranchSCMRevision(targetHead, "target-hash");
        BranchSCMRevision source = new BranchSCMRevision(new BranchSCMHead("source"), "source-hash");
        SCMRevision revision = new MergeRequestSCMRevision(head, target, source);

        String statusName =
                GitLabPipelineStatusNotifier.getStatusName(sourceContext, "merge", revision, new hudson.EnvVars());

        assertThat(
                statusName,
                is(GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_PREFIX
                        + GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_DELIMITER
                        + "mr-merge"));
    }

    @Test
    public void should_set_tag_status_name() {
        GitLabSCMSourceContext sourceContext = new GitLabSCMSourceContext(null, null);

        GitTagSCMHead head = new GitTagSCMHead("tagName", 0);
        SCMRevision revision = new GitTagSCMRevision(head, "tag-hash");

        String statusName =
                GitLabPipelineStatusNotifier.getStatusName(sourceContext, null, revision, new hudson.EnvVars());

        assertThat(
                statusName,
                is(GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_PREFIX
                        + GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_DELIMITER
                        + "tag"));
    }

    @Test
    public void should_set_branch_ref_name() {
        String branchName = "branch_name";
        BranchSCMHead head = new BranchSCMHead(branchName);
        SCMRevision revision = new BranchSCMRevision(head, "hash");

        String refName = GitLabPipelineStatusNotifier.getRevisionRef(revision);

        assertThat(refName, is(branchName));
    }

    @Test
    public void should_set_merge_request_ref_name() {
        String sourceBranchName = "sourceBranchName";
        String targetBranchName = "targetBranchName";

        BranchSCMHead targetHead = new BranchSCMHead(targetBranchName);
        MergeRequestSCMHead head =
                new MergeRequestSCMHead("MR-123", 123, targetHead, null, null, null, null, null, null);

        BranchSCMRevision target = new BranchSCMRevision(targetHead, "target-hash");
        BranchSCMRevision source = new BranchSCMRevision(new BranchSCMHead(sourceBranchName), "source-hash");
        SCMRevision revision = new MergeRequestSCMRevision(head, target, source);

        String refName = GitLabPipelineStatusNotifier.getRevisionRef(revision);

        assertThat(refName, is(sourceBranchName));
    }

    @Test
    public void should_set_tag_ref_name() {
        String tagName = "tagName";
        GitTagSCMHead head = new GitTagSCMHead(tagName, 0);
        SCMRevision revision = new GitTagSCMRevision(head, "tag-hash");

        String refName = GitLabPipelineStatusNotifier.getRevisionRef(revision);

        assertThat(refName, is(tagName));
    }

    @Test
    public void should_route_mr_statuses_to_matching_merge_request_event_pipeline() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline mrPipeline = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenAnswer(inv -> pagerOf(Collections.singletonList(mrPipeline)));

        BranchSCMHead targetHead = new BranchSCMHead("target");
        for (ChangeRequestCheckoutStrategy strategy : ChangeRequestCheckoutStrategy.values()) {
            MergeRequestSCMHead head = new MergeRequestSCMHead(
                    "MR-123-" + strategy, 123, targetHead, strategy, null, null, "target/project", "source", null);
            SCMRevision revision = new MergeRequestSCMRevision(
                    head,
                    new BranchSCMRevision(targetHead, "target-sha"),
                    new BranchSCMRevision(new BranchSCMHead("source"), "source-sha"));
            for (Constants.CommitBuildState state : new Constants.CommitBuildState[] {
                Constants.CommitBuildState.PENDING,
                Constants.CommitBuildState.RUNNING,
                Constants.CommitBuildState.SUCCESS
            }) {
                CommitStatus status = new CommitStatus();
                GitLabPipelineStatusNotifier.sendCommitStatus(
                        api, "target/project", "source-sha", state, status, revision);
                assertThat(status.getRef(), is("refs/merge-requests/123/head"));
                assertThat(status.getPipelineId(), is(500L));
                Mockito.verify(commitsApi).addCommitStatus(42L, "source-sha", state, status);
            }
        }
        Mockito.verify(mrApi, Mockito.never()).getMergeRequest(eq("target/project"), anyLong());
    }

    @Test
    public void should_prefer_merge_request_event_pipeline_over_newer_branch_pipeline() throws Exception {
        Pipeline branchPipeline = pipeline(600L, 42L, "source-sha", "source", "push");
        Pipeline mrPipeline = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");

        Pipeline selected = GitLabPipelineStatusNotifier.selectMergeRequestPipeline(
                Arrays.asList(branchPipeline, mrPipeline), "source-sha");

        assertThat(selected, is(mrPipeline));
    }

    @Test
    public void should_select_newest_pipeline_within_same_tier() {
        Pipeline olderMr = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pipeline newerMr = pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        assertThat(
                GitLabPipelineStatusNotifier.selectMergeRequestPipeline(Arrays.asList(olderMr, newerMr), "source-sha"),
                is(newerMr));

        Pipeline olderBranch = pipeline(100L, 42L, "source-sha", "source", "push");
        Pipeline newerBranch = pipeline(105L, 42L, "source-sha", "source", "external");
        assertThat(
                GitLabPipelineStatusNotifier.selectMergeRequestPipeline(
                        Arrays.asList(olderBranch, newerBranch), "source-sha"),
                is(newerBranch));
    }

    @Test
    public void should_route_mr_status_to_existing_branch_push_pipeline() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline pushPipeline = pipeline(300L, 42L, "source-sha", "feature-branch", "push");
        Pager<Pipeline> pager = pagerOf(Collections.singletonList(pushPipeline));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(pager);

        SCMRevision revision = mrRevision(123L, "target/project", "feature-branch", "source-sha");
        CommitStatus status = new CommitStatus();
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.RUNNING, status, revision);

        assertThat(status.getRef(), is("feature-branch"));
        assertThat(status.getPipelineId(), is(300L));
        Mockito.verify(commitsApi).addCommitStatus(42L, "source-sha", Constants.CommitBuildState.RUNNING, status);
    }

    @Test
    public void should_route_fork_mr_status_to_fork_pipeline_project() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        // Non-member fork MR where GitLab created the merge_request_event pipeline in the fork project (id=99)
        Pipeline forkMrPipeline = pipeline(700L, 99L, "source-sha", "fork-branch", "merge_request_event");
        Pager<Pipeline> pager = pagerOf(Collections.singletonList(forkMrPipeline));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(pager);

        SCMRevision revision = mrRevision(123L, "fork/project", "fork-branch", "source-sha");
        CommitStatus status = new CommitStatus();
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.SUCCESS, status, revision);

        assertThat(status.getRef(), is("fork-branch"));
        assertThat(status.getPipelineId(), is(700L));
        Mockito.verify(commitsApi).addCommitStatus(99L, "source-sha", Constants.CommitBuildState.SUCCESS, status);
    }

    @Test
    public void should_fallback_to_source_project_and_branch_when_no_matching_pipeline_exists() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        // Existing pipeline is for an older commit / merged-result commit, not source-sha
        Pipeline otherShaPipeline =
                pipeline(400L, 42L, "other-sha", "refs/merge-requests/123/merge", "merge_request_event");
        Pager<Pipeline> pager = pagerOf(Collections.singletonList(otherShaPipeline));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(pager);

        MergeRequest mr = new MergeRequest();
        mr.setSourceProjectId(99L);
        mr.setHeadPipeline(otherShaPipeline);
        Mockito.when(mrApi.getMergeRequest("target/project", 123L)).thenReturn(mr);

        SCMRevision revision = mrRevision(123L, "fork/project", "feature-branch", "source-sha");
        CommitStatus status = new CommitStatus();
        status.setPipelineId(999L);
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.PENDING, status, revision);

        assertThat(status.getRef(), is("feature-branch"));
        assertThat(status.getPipelineId(), nullValue());
        Mockito.verify(commitsApi).addCommitStatus(99L, "source-sha", Constants.CommitBuildState.PENDING, status);
    }

    @Test
    public void should_use_mr_head_pipeline_when_pipeline_list_call_fails() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenThrow(new GitLabApiException("temporary failure"));

        Pipeline headPipeline =
                pipeline(800L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        MergeRequest mr = new MergeRequest();
        mr.setSourceProjectId(99L);
        mr.setHeadPipeline(headPipeline);
        Mockito.when(mrApi.getMergeRequest("target/project", 123L)).thenReturn(mr);

        SCMRevision revision = mrRevision(123L, "fork/project", "feature-branch", "source-sha");
        CommitStatus status = new CommitStatus();
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.RUNNING, status, revision);

        assertThat(status.getRef(), is("refs/merge-requests/123/head"));
        assertThat(status.getPipelineId(), is(800L));
        Mockito.verify(commitsApi).addCommitStatus(42L, "source-sha", Constants.CommitBuildState.RUNNING, status);
    }

    @Test
    public void should_fallback_to_origin_project_path_when_mr_lookups_fail() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenThrow(new GitLabApiException("pipelines error"));
        Mockito.when(mrApi.getMergeRequest("target/project", 123L)).thenThrow(new GitLabApiException("mr error"));

        SCMRevision revision = mrRevision(123L, "fork/project", "feature-branch", "source-sha");
        CommitStatus status = new CommitStatus();
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.PENDING, status, revision);

        assertThat(status.getRef(), is("feature-branch"));
        assertThat(status.getPipelineId(), nullValue());
        Mockito.verify(commitsApi)
                .addCommitStatus("fork/project", "source-sha", Constants.CommitBuildState.PENDING, status);
    }

    @Test
    public void should_resolve_project_when_matching_pipeline_has_null_project_id() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline mrRefWithoutProject = pipeline(501L, null, "source-sha", "refs/merge-requests/123/head", null);
        Pager<Pipeline> pager = pagerOf(Collections.singletonList(mrRefWithoutProject));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(pager);

        SCMRevision revision = mrRevision(123L, "fork/project", "feature-branch", "source-sha");
        CommitStatus status = new CommitStatus();
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.RUNNING, status, revision);

        assertThat(status.getRef(), is("refs/merge-requests/123/head"));
        assertThat(status.getPipelineId(), is(501L));
        Mockito.verify(commitsApi)
                .addCommitStatus("target/project", "source-sha", Constants.CommitBuildState.RUNNING, status);
    }

    @Test
    public void should_send_branch_and_tag_statuses_with_original_refs() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        SCMRevision[] revisions = {
            new BranchSCMRevision(new BranchSCMHead("branch"), "sha"),
            new GitTagSCMRevision(new GitTagSCMHead("tag", 0), "sha")
        };
        String[] refs = {"branch", "tag"};
        for (int i = 0; i < revisions.length; i++) {
            CommitStatus status = new CommitStatus();
            GitLabPipelineStatusNotifier.sendCommitStatus(
                    api, "target/project", "sha", Constants.CommitBuildState.PENDING, status, revisions[i]);
            assertThat(status.getRef(), is(refs[i]));
            Mockito.verify(commitsApi)
                    .addCommitStatus("target/project", "sha", Constants.CommitBuildState.PENDING, status);
        }
    }

    @Test(expected = GitLabApiException.class)
    public void should_propagate_status_api_failure() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        CommitStatus status = new CommitStatus();
        SCMRevision revision = new BranchSCMRevision(new BranchSCMHead("branch"), "sha");
        Mockito.doThrow(new GitLabApiException("failure"))
                .when(commitsApi)
                .addCommitStatus("target/project", "sha", Constants.CommitBuildState.PENDING, status);
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "sha", Constants.CommitBuildState.PENDING, status, revision);
    }

    @Test
    public void should_search_all_mr_pipeline_pages_for_older_revision_and_prefer_mr_event() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline newerOtherSha =
                pipeline(900L, 42L, "newer-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pipeline page1Push = pipeline(850L, 42L, "older-sha", "feature-branch", "push");
        Pipeline page2MrEvent = pipeline(800L, 42L, "older-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pager<Pipeline> multiPage =
                pagerOfPages(Arrays.asList(newerOtherSha, page1Push), Collections.singletonList(page2MrEvent));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(multiPage);

        SCMRevision revision = mrRevision(123L, "target/project", "feature-branch", "older-sha");
        CommitStatus status = new CommitStatus();
        status.setName("jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "older-sha", Constants.CommitBuildState.SUCCESS, status, revision);

        assertThat(status.getRef(), is("refs/merge-requests/123/head"));
        assertThat(status.getPipelineId(), is(800L));
        Mockito.verify(commitsApi).addCommitStatus(42L, "older-sha", Constants.CommitBuildState.SUCCESS, status);
        Mockito.verify(mrApi, Mockito.never()).getMergeRequest(eq("target/project"), anyLong());
    }

    @Test
    public void should_find_older_revision_pipeline_present_only_on_later_page() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline page1Other = pipeline(900L, 42L, "newer-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pipeline page2Match = pipeline(750L, 42L, "older-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pager<Pipeline> multiPage =
                pagerOfPages(Collections.singletonList(page1Other), Collections.singletonList(page2Match));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(multiPage);

        SCMRevision revision = mrRevision(123L, "target/project", "feature-branch", "older-sha");
        CommitStatus status = new CommitStatus();
        status.setName("jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "older-sha", Constants.CommitBuildState.SUCCESS, status, revision);

        assertThat(status.getRef(), is("refs/merge-requests/123/head"));
        assertThat(status.getPipelineId(), is(750L));
        Mockito.verify(commitsApi).addCommitStatus(42L, "older-sha", Constants.CommitBuildState.SUCCESS, status);
    }

    @Test
    public void should_cancel_superseded_fallback_pending_status_when_mr_pipeline_appears_before_running()
            throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        MergeRequest mr = new MergeRequest();
        mr.setSourceProjectId(99L);
        Mockito.when(mrApi.getMergeRequest("target/project", 123L)).thenReturn(mr);

        Pipeline mrPipeline = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pager<Pipeline> emptyPager = pagerOf(Collections.emptyList());
        Pager<Pipeline> mrPagerForRunning = pagerOf(Collections.singletonList(mrPipeline));
        Pager<Pipeline> mrPagerForSuccess = pagerOf(Collections.singletonList(mrPipeline));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(emptyPager, mrPagerForRunning, mrPagerForSuccess);

        CommitStatus fallbackCreated = new CommitStatus();
        fallbackCreated.setPipelineId(100L);
        Mockito.when(commitsApi.addCommitStatus(
                        eq(99L), eq("source-sha"), eq(Constants.CommitBuildState.PENDING), Mockito.any()))
                .thenReturn(fallbackCreated);

        SCMRevision revision = mrRevision(123L, "fork/project", "feature-branch", "source-sha");

        // 1. PENDING falls back to branch pipeline #100
        CommitStatus pendingStatus = new CommitStatus();
        pendingStatus.setName("jenkinsci/mr-head");
        pendingStatus.setTargetUrl("https://jenkins.example/job/1");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.PENDING, pendingStatus, revision);
        assertThat(pendingStatus.getRef(), is("feature-branch"));
        assertThat(pendingStatus.getPipelineId(), nullValue());

        // 2. RUNNING routes to MR pipeline #500 and cancels superseded fallback pipeline #100
        CommitStatus runningStatus = new CommitStatus();
        runningStatus.setName("jenkinsci/mr-head");
        runningStatus.setTargetUrl("https://jenkins.example/job/1");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.RUNNING, runningStatus, revision);
        assertThat(runningStatus.getRef(), is("refs/merge-requests/123/head"));
        assertThat(runningStatus.getPipelineId(), is(500L));

        ArgumentCaptor<CommitStatus> cancelCaptor = ArgumentCaptor.forClass(CommitStatus.class);
        Mockito.verify(commitsApi)
                .addCommitStatus(
                        eq(99L), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), cancelCaptor.capture());
        assertThat(cancelCaptor.getValue().getRef(), is("feature-branch"));
        assertThat(cancelCaptor.getValue().getPipelineId(), is(100L));
        assertThat(cancelCaptor.getValue().getName(), is("jenkinsci/mr-head"));

        // 3. SUCCESS updates only MR pipeline #500 (fallback #100 already resolved)
        CommitStatus successStatus = new CommitStatus();
        successStatus.setName("jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.SUCCESS, successStatus, revision);
        Mockito.verify(commitsApi)
                .addCommitStatus(42L, "source-sha", Constants.CommitBuildState.SUCCESS, successStatus);
        Mockito.verify(commitsApi, Mockito.never())
                .addCommitStatus(eq(99L), eq("source-sha"), eq(Constants.CommitBuildState.SUCCESS), Mockito.any());
    }

    @Test
    public void should_update_previous_pipeline_on_completion_when_newer_pipeline_appears() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline olderMr = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pipeline newerMr = pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pager<Pipeline> runningPager = pagerOf(Collections.singletonList(olderMr));
        Pager<Pipeline> successPager = pagerOf(Arrays.asList(newerMr, olderMr));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(runningPager, successPager);

        SCMRevision revision = mrRevision(123L, "target/project", "feature-branch", "source-sha");

        CommitStatus runningStatus = new CommitStatus();
        runningStatus.setName("jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.RUNNING, runningStatus, revision);

        CommitStatus successStatus = new CommitStatus();
        successStatus.setName("jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.SUCCESS, successStatus, revision);

        ArgumentCaptor<CommitStatus> successCaptor = ArgumentCaptor.forClass(CommitStatus.class);
        Mockito.verify(commitsApi, Mockito.times(2))
                .addCommitStatus(
                        eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.SUCCESS), successCaptor.capture());
        List<CommitStatus> sent = successCaptor.getAllValues();
        assertThat(sent.get(0).getPipelineId(), is(505L));
        assertThat(sent.get(1).getPipelineId(), is(500L));
        assertThat(sent.get(1).getRef(), is("refs/merge-requests/123/head"));
    }

    @Test
    public void should_not_fail_primary_status_when_reconciling_superseded_pipeline_fails() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline olderMr = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pipeline newerMr = pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pager<Pipeline> runningPager = pagerOf(Collections.singletonList(olderMr));
        Pager<Pipeline> successPager = pagerOf(Arrays.asList(newerMr, olderMr));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(runningPager, successPager);

        Mockito.when(commitsApi.addCommitStatus(
                        eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.SUCCESS), Mockito.any()))
                .thenAnswer(inv -> {
                    CommitStatus s = inv.getArgument(3);
                    if (Long.valueOf(500L).equals(s.getPipelineId())) {
                        throw new GitLabApiException("archived pipeline");
                    }
                    return s;
                });

        SCMRevision revision = mrRevision(123L, "target/project", "feature-branch", "source-sha");
        CommitStatus running = new CommitStatus();
        running.setName("jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.RUNNING, running, revision);

        CommitStatus success = new CommitStatus();
        success.setName("jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.SUCCESS, success, revision);
        assertThat(success.getPipelineId(), is(505L));
    }

    @Test
    public void should_isolate_status_tracking_across_different_gitlab_servers() throws Exception {
        GitLabApi apiA = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApiA = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApiA = Mockito.mock(MergeRequestApi.class);
        Mockito.when(apiA.getGitLabServerUrl()).thenReturn("https://gitlab-a.example.com/");
        Mockito.when(apiA.getCommitsApi()).thenReturn(commitsApiA);
        Mockito.when(apiA.getMergeRequestApi()).thenReturn(mrApiA);

        GitLabApi apiB = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApiB = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApiB = Mockito.mock(MergeRequestApi.class);
        Mockito.when(apiB.getGitLabServerUrl()).thenReturn("https://gitlab-b.example.com");
        Mockito.when(apiB.getCommitsApi()).thenReturn(commitsApiB);
        Mockito.when(apiB.getMergeRequestApi()).thenReturn(mrApiB);

        Pipeline serverAPipe1 =
                pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pipeline serverAPipe2 =
                pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pager<Pipeline> pagerA1 = pagerOf(Collections.singletonList(serverAPipe1));
        Pager<Pipeline> pagerA2 = pagerOf(Arrays.asList(serverAPipe2, serverAPipe1));
        Mockito.when(mrApiA.getMergeRequestPipelines(eq("org/repo"), eq(123L), anyInt()))
                .thenReturn(pagerA1, pagerA2);

        Pipeline serverBPipe = pipeline(700L, 84L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pager<Pipeline> pagerB1 = pagerOf(Collections.singletonList(serverBPipe));
        Pager<Pipeline> pagerB2 = pagerOf(Collections.singletonList(serverBPipe));
        Mockito.when(mrApiB.getMergeRequestPipelines(eq("org/repo"), eq(123L), anyInt()))
                .thenReturn(pagerB1, pagerB2);

        SCMRevision revision = mrRevision(123L, "org/repo", "feature-branch", "source-sha");

        // Server A starts RUNNING on pipeline #500
        CommitStatus runningA = new CommitStatus();
        runningA.setName("jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                apiA, "org/repo", "source-sha", Constants.CommitBuildState.RUNNING, runningA, revision);

        // Server B runs and finishes on pipeline #700 for the identical path/MR/SHA/name
        CommitStatus runningB = new CommitStatus();
        runningB.setName("jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                apiB, "org/repo", "source-sha", Constants.CommitBuildState.RUNNING, runningB, revision);
        CommitStatus successB = new CommitStatus();
        successB.setName("jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                apiB, "org/repo", "source-sha", Constants.CommitBuildState.SUCCESS, successB, revision);

        // Server B must never touch Server A's pipeline #500
        Mockito.verify(commitsApiB, Mockito.never())
                .addCommitStatus(eq(42L), eq("source-sha"), Mockito.any(), Mockito.any());
        Mockito.verify(commitsApiB, Mockito.never())
                .addCommitStatus(
                        Mockito.any(), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), Mockito.any());

        // Server A finishes on newer pipeline #505 and must still reconcile its own pipeline #500
        CommitStatus successA = new CommitStatus();
        successA.setName("jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                apiA, "org/repo", "source-sha", Constants.CommitBuildState.SUCCESS, successA, revision);

        ArgumentCaptor<CommitStatus> captorA = ArgumentCaptor.forClass(CommitStatus.class);
        Mockito.verify(commitsApiA, Mockito.times(2))
                .addCommitStatus(eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.SUCCESS), captorA.capture());
        assertThat(captorA.getAllValues().get(0).getPipelineId(), is(505L));
        assertThat(captorA.getAllValues().get(1).getPipelineId(), is(500L));
    }

    @Test
    public void should_serialize_delayed_pending_and_reject_obsolete_queued_notifications() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getGitLabServerUrl()).thenReturn("https://gitlab.example.com");
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        MergeRequest mr = new MergeRequest();
        mr.setSourceProjectId(99L);
        Mockito.when(mrApi.getMergeRequest("target/project", 123L)).thenReturn(mr);

        Pipeline mrPipeline = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pager<Pipeline> emptyPager = pagerOf(Collections.emptyList());
        Pager<Pipeline> mrPagerForRunning = pagerOf(Collections.singletonList(mrPipeline));
        Pager<Pipeline> mrPagerForSuccess = pagerOf(Collections.singletonList(mrPipeline));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(emptyPager, mrPagerForRunning, mrPagerForSuccess);

        CountDownLatch pendingPosted = new CountDownLatch(1);
        CountDownLatch allowPendingToFinish = new CountDownLatch(1);
        Mockito.when(commitsApi.addCommitStatus(
                        eq(99L), eq("source-sha"), eq(Constants.CommitBuildState.PENDING), Mockito.any()))
                .thenAnswer(inv -> {
                    pendingPosted.countDown();
                    assertThat(allowPendingToFinish.await(5, TimeUnit.SECONDS), is(true));
                    CommitStatus created = new CommitStatus();
                    created.setPipelineId(100L);
                    return created;
                });

        SCMRevision revision = mrRevision(123L, "fork/project", "feature-branch", "source-sha");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // 1. Delayed PENDING enters first and blocks in HTTP POST; RUNNING arrives concurrently
            Future<Boolean> pendingFuture = pool.submit(() -> {
                CommitStatus pending = new CommitStatus();
                pending.setName("jenkinsci/mr-head");
                return GitLabPipelineStatusNotifier.sendCommitStatus(
                        api,
                        "target/project",
                        "source-sha",
                        Constants.CommitBuildState.PENDING,
                        pending,
                        revision,
                        () -> true);
            });
            assertThat(pendingPosted.await(5, TimeUnit.SECONDS), is(true));

            Future<Boolean> runningFuture = pool.submit(() -> {
                CommitStatus running = new CommitStatus();
                running.setName("jenkinsci/mr-head");
                return GitLabPipelineStatusNotifier.sendCommitStatus(
                        api,
                        "target/project",
                        "source-sha",
                        Constants.CommitBuildState.RUNNING,
                        running,
                        revision,
                        null);
            });

            // Release delayed PENDING: serialization guarantees RUNNING waits, then cancels #100 (never #500)
            allowPendingToFinish.countDown();
            assertThat(pendingFuture.get(5, TimeUnit.SECONDS), is(true));
            assertThat(runningFuture.get(5, TimeUnit.SECONDS), is(true));

            Mockito.verify(commitsApi)
                    .addCommitStatus(eq(99L), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), Mockito.any());
            Mockito.verify(commitsApi, Mockito.never())
                    .addCommitStatus(eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), Mockito.any());

            // 2. Late PENDING arriving while RUNNING is active must be rejected without touching GitLab
            CommitStatus latePendingWhileRunning = new CommitStatus();
            latePendingWhileRunning.setName("jenkinsci/mr-head");
            assertThat(
                    GitLabPipelineStatusNotifier.sendCommitStatus(
                            api,
                            "target/project",
                            "source-sha",
                            Constants.CommitBuildState.PENDING,
                            latePendingWhileRunning,
                            revision,
                            () -> true),
                    is(false));

            // 3. Complete build on #500, then verify an obsolete queued callback (shouldSend=false) is dropped
            CommitStatus success = new CommitStatus();
            success.setName("jenkinsci/mr-head");
            assertThat(
                    GitLabPipelineStatusNotifier.sendCommitStatus(
                            api,
                            "target/project",
                            "source-sha",
                            Constants.CommitBuildState.SUCCESS,
                            success,
                            revision,
                            null),
                    is(true));

            CommitStatus obsoletePendingAfterComplete = new CommitStatus();
            obsoletePendingAfterComplete.setName("jenkinsci/mr-head");
            assertThat(
                    GitLabPipelineStatusNotifier.sendCommitStatus(
                            api,
                            "target/project",
                            "source-sha",
                            Constants.CommitBuildState.PENDING,
                            obsoletePendingAfterComplete,
                            revision,
                            () -> false),
                    is(false));

            Mockito.verify(commitsApi, Mockito.times(1))
                    .addCommitStatus(
                            Mockito.any(), eq("source-sha"), eq(Constants.CommitBuildState.PENDING), Mockito.any());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void should_pin_active_and_unresolved_states_during_cache_churn() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getGitLabServerUrl()).thenReturn("https://gitlab.example.com");
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        MergeRequest mr = new MergeRequest();
        mr.setSourceProjectId(99L);
        Mockito.when(mrApi.getMergeRequest("target/project", 123L)).thenReturn(mr);

        Pipeline mrPipe500 = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pipeline mrPipe505 = pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pager<Pipeline> emptyPager = pagerOf(Collections.emptyList());
        Pager<Pipeline> runningPager = pagerOf(Collections.singletonList(mrPipe500));
        Pager<Pipeline> successPager = pagerOf(Arrays.asList(mrPipe505, mrPipe500));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(emptyPager, runningPager, successPager);

        // Churn helper for unrelated MRs
        Mockito.when(mrApi.getMergeRequestPipelines(eq("churn/project"), anyLong(), anyInt()))
                .thenAnswer(inv -> {
                    long iid = inv.getArgument(1);
                    return pagerOf(Collections.singletonList(pipeline(
                            10_000L + iid,
                            77L,
                            "churn-sha-" + iid,
                            "refs/merge-requests/" + iid + "/head",
                            "merge_request_event")));
                });

        CountDownLatch pendingInFlight = new CountDownLatch(1);
        CountDownLatch allowPendingComplete = new CountDownLatch(1);
        Mockito.when(commitsApi.addCommitStatus(
                        eq(99L), eq("source-sha"), eq(Constants.CommitBuildState.PENDING), Mockito.any()))
                .thenAnswer(inv -> {
                    pendingInFlight.countDown();
                    assertThat(allowPendingComplete.await(5, TimeUnit.SECONDS), is(true));
                    CommitStatus created = new CommitStatus();
                    created.setPipelineId(100L);
                    return created;
                });

        SCMRevision revision = mrRevision(123L, "fork/project", "feature-branch", "source-sha");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> pendingFuture = pool.submit(() -> {
                CommitStatus pending = new CommitStatus();
                pending.setName("jenkinsci/mr-head");
                return GitLabPipelineStatusNotifier.sendCommitStatus(
                        api,
                        "target/project",
                        "source-sha",
                        Constants.CommitBuildState.PENDING,
                        pending,
                        revision,
                        null);
            });
            assertThat(pendingInFlight.await(5, TimeUnit.SECONDS), is(true));

            // Churn 1,200 other keys while PENDING holds the monitor
            for (long i = 1; i <= 1200; i++) {
                SCMRevision churnRev = mrRevision(i, "churn/project", "b-" + i, "churn-sha-" + i);
                CommitStatus churnStatus = new CommitStatus();
                churnStatus.setName("jenkinsci/mr-head");
                GitLabPipelineStatusNotifier.sendCommitStatus(
                        api,
                        "churn/project",
                        "churn-sha-" + i,
                        Constants.CommitBuildState.SUCCESS,
                        churnStatus,
                        churnRev);
            }

            // RUNNING for the same key must still serialize behind the pinned monitor
            Future<Boolean> runningFuture = pool.submit(() -> {
                CommitStatus running = new CommitStatus();
                running.setName("jenkinsci/mr-head");
                return GitLabPipelineStatusNotifier.sendCommitStatus(
                        api,
                        "target/project",
                        "source-sha",
                        Constants.CommitBuildState.RUNNING,
                        running,
                        revision,
                        null);
            });

            allowPendingComplete.countDown();
            assertThat(pendingFuture.get(5, TimeUnit.SECONDS), is(true));
            assertThat(runningFuture.get(5, TimeUnit.SECONDS), is(true));

            Mockito.verify(commitsApi)
                    .addCommitStatus(eq(99L), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), Mockito.any());
            Mockito.verify(commitsApi, Mockito.never())
                    .addCommitStatus(eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), Mockito.any());

            // Churn another 1,200 keys while RUNNING on #500 is unresolved (inUseCount == 0, running == true)
            for (long i = 1201; i <= 2400; i++) {
                SCMRevision churnRev = mrRevision(i, "churn/project", "b-" + i, "churn-sha-" + i);
                CommitStatus churnStatus = new CommitStatus();
                churnStatus.setName("jenkinsci/mr-head");
                GitLabPipelineStatusNotifier.sendCommitStatus(
                        api,
                        "churn/project",
                        "churn-sha-" + i,
                        Constants.CommitBuildState.SUCCESS,
                        churnStatus,
                        churnRev);
            }

            // Completion switches to newer #505 and must still reconcile pinned #500
            CommitStatus success = new CommitStatus();
            success.setName("jenkinsci/mr-head");
            GitLabPipelineStatusNotifier.sendCommitStatus(
                    api, "target/project", "source-sha", Constants.CommitBuildState.SUCCESS, success, revision);

            ArgumentCaptor<CommitStatus> captor = ArgumentCaptor.forClass(CommitStatus.class);
            Mockito.verify(commitsApi, Mockito.times(2))
                    .addCommitStatus(
                            eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.SUCCESS), captor.capture());
            assertThat(captor.getAllValues().get(0).getPipelineId(), is(505L));
            assertThat(captor.getAllValues().get(1).getPipelineId(), is(500L));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void should_recover_and_reconcile_open_previous_pipeline_after_restart() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getGitLabServerUrl()).thenReturn("https://gitlab.example.com");
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline preRestartPipeline =
                pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        preRestartPipeline.setStatus(PipelineStatus.RUNNING);
        Pipeline unrelatedCompleted =
                pipeline(490L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        unrelatedCompleted.setStatus(PipelineStatus.SUCCESS);
        Pipeline postRestartNewer =
                pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        postRestartNewer.setStatus(PipelineStatus.RUNNING);

        Pager<Pipeline> runningPager = pagerOf(Collections.singletonList(preRestartPipeline));
        Pager<Pipeline> completionPager =
                pagerOf(Arrays.asList(postRestartNewer, preRestartPipeline, unrelatedCompleted));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(runningPager, completionPager);

        // GitLab reports jenkinsci/mr-head is still "running" on preRestartPipeline #500 for this build
        String buildUrl = "https://jenkins.example/job/project/job/MR-123/42/display/redirect";
        CommitStatus openOn500 = new CommitStatus();
        openOn500.setId(10L);
        openOn500.setName("jenkinsci/mr-head");
        openOn500.setPipelineId(500L);
        openOn500.setStatus("running");
        openOn500.setTargetUrl(buildUrl);
        Mockito.when(commitsApi.getCommitStatuses(eq(42L), eq("source-sha"), Mockito.any(CommitStatusFilter.class)))
                .thenReturn(Collections.singletonList(openOn500));

        SCMRevision revision = mrRevision(123L, "target/project", "feature-branch", "source-sha");

        // 1. Before restart: RUNNING posted to #500
        CommitStatus running = new CommitStatus();
        running.setName("jenkinsci/mr-head");
        running.setTargetUrl(buildUrl);
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.RUNNING, running, revision);

        // 2. Simulate Jenkins restart wiping all in-memory tracking state
        GitLabPipelineStatusNotifier.clearTrackedMergeRequestStatuses();

        // 3. After restart: completion selects newer #505, recovers open #500 from GitLab, and reconciles both
        CommitStatus success = new CommitStatus();
        success.setName("jenkinsci/mr-head");
        success.setTargetUrl(buildUrl);
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.SUCCESS, success, revision);

        ArgumentCaptor<CommitStatusFilter> filterCaptor = ArgumentCaptor.forClass(CommitStatusFilter.class);
        Mockito.verify(commitsApi).getCommitStatuses(eq(42L), eq("source-sha"), filterCaptor.capture());
        assertThat(
                filterCaptor
                        .getValue()
                        .getQueryParams()
                        .getFormValues()
                        .get("all")
                        .getValue(),
                is(Boolean.TRUE));
        assertThat(
                filterCaptor
                        .getValue()
                        .getQueryParams()
                        .getFormValues()
                        .get("name")
                        .getValue(),
                is("jenkinsci/mr-head"));
        assertThat(
                filterCaptor
                        .getValue()
                        .getQueryParams()
                        .getFormValues()
                        .get("ref")
                        .getValue(),
                is("refs/merge-requests/123/head"));

        ArgumentCaptor<CommitStatus> captor = ArgumentCaptor.forClass(CommitStatus.class);
        Mockito.verify(commitsApi, Mockito.times(2))
                .addCommitStatus(eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.SUCCESS), captor.capture());
        assertThat(captor.getAllValues().get(0).getPipelineId(), is(505L));
        assertThat(captor.getAllValues().get(1).getPipelineId(), is(500L));
    }

    @Test
    public void should_not_reconcile_other_mr_status_on_shared_branch_pipeline_during_recovery() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getGitLabServerUrl()).thenReturn("https://gitlab.example.com");
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline mrAPipeline = pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        mrAPipeline.setStatus(PipelineStatus.RUNNING);
        Pipeline sharedBranchPipeline = pipeline(100L, 42L, "source-sha", "shared-branch", "push");
        sharedBranchPipeline.setStatus(PipelineStatus.RUNNING);

        Pager<Pipeline> mrAPager = pagerOf(Arrays.asList(mrAPipeline, sharedBranchPipeline));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(mrAPager);

        // Shared branch pipeline #100 has an open jenkinsci/mr-head status belonging to MR B (MR-456), not MR A
        // (MR-123)
        CommitStatus mrBStatus = new CommitStatus();
        mrBStatus.setId(20L);
        mrBStatus.setName("jenkinsci/mr-head");
        mrBStatus.setPipelineId(100L);
        mrBStatus.setStatus("running");
        mrBStatus.setTargetUrl("https://jenkins.example/job/project/job/MR-456/7/display/redirect");
        Mockito.when(commitsApi.getCommitStatuses(eq(42L), eq("source-sha"), Mockito.any(CommitStatusFilter.class)))
                .thenReturn(Collections.singletonList(mrBStatus));

        SCMRevision mrARevision = mrRevision(123L, "target/project", "shared-branch", "source-sha");
        CommitStatus mrASuccess = new CommitStatus();
        mrASuccess.setName("jenkinsci/mr-head");
        mrASuccess.setTargetUrl("https://jenkins.example/job/project/job/MR-123/1/display/redirect");

        GitLabPipelineStatusNotifier.sendCommitStatus(
                api,
                "target/project",
                "source-sha",
                Constants.CommitBuildState.SUCCESS,
                mrASuccess,
                mrARevision,
                null,
                "https://jenkins.example/job/project/job/MR-123/");

        // Only MR A's pipeline #505 is updated; MR B's status on #100 is untouched
        Mockito.verify(commitsApi, Mockito.times(1))
                .addCommitStatus(eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.SUCCESS), Mockito.any());
        Mockito.verify(commitsApi, Mockito.never())
                .addCommitStatus(
                        Mockito.any(), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), Mockito.any());
    }

    @Test
    public void should_handle_paged_recovery_runtime_exception_without_aborting_tracked_reconciliation()
            throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getGitLabServerUrl()).thenReturn("https://gitlab.example.com");
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline tracked500 = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        tracked500.setStatus(PipelineStatus.RUNNING);
        Pipeline thirdPipeline480 = pipeline(480L, 42L, "source-sha", "feature-branch", "push");
        thirdPipeline480.setStatus(PipelineStatus.RUNNING);
        Pipeline newer505 = pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        newer505.setStatus(PipelineStatus.RUNNING);

        Pager<Pipeline> runningPager = pagerOf(Collections.singletonList(tracked500));
        Pager<Pipeline> completionPager = pagerOf(Arrays.asList(newer505, tracked500, thirdPipeline480));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(runningPager, completionPager);

        // Pager.all() inside getCommitStatuses wraps later-page GitLabApiException in RuntimeException
        Mockito.when(commitsApi.getCommitStatuses(eq(42L), eq("source-sha"), Mockito.any(CommitStatusFilter.class)))
                .thenThrow(new RuntimeException(new GitLabApiException("page 2 error")));

        SCMRevision revision = mrRevision(123L, "target/project", "feature-branch", "source-sha");
        String buildUrl = "https://jenkins.example/job/project/job/MR-123/1/display/redirect";

        CommitStatus running = new CommitStatus();
        running.setName("jenkinsci/mr-head");
        running.setTargetUrl(buildUrl);
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.RUNNING, running, revision);

        CommitStatus success = new CommitStatus();
        success.setName("jenkinsci/mr-head");
        success.setTargetUrl(buildUrl);
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.SUCCESS, success, revision);

        // Both primary #505 AND tracked #500 must still receive SUCCESS despite #480 recovery error
        ArgumentCaptor<CommitStatus> captor = ArgumentCaptor.forClass(CommitStatus.class);
        Mockito.verify(commitsApi, Mockito.times(2))
                .addCommitStatus(eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.SUCCESS), captor.capture());
        assertThat(captor.getAllValues().get(0).getPipelineId(), is(505L));
        assertThat(captor.getAllValues().get(1).getPipelineId(), is(500L));
    }

    @Test
    public void should_cancel_and_release_tracked_pending_status_when_queue_item_canceled() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getGitLabServerUrl()).thenReturn("https://gitlab.example.com");
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        MergeRequest mr = new MergeRequest();
        mr.setSourceProjectId(99L);
        Mockito.when(mrApi.getMergeRequest("target/project", 123L)).thenReturn(mr);
        Pager<Pipeline> emptyPager = pagerOf(Collections.emptyList());
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(emptyPager);

        CommitStatus createdPending = new CommitStatus();
        createdPending.setPipelineId(100L);
        Mockito.when(commitsApi.addCommitStatus(
                        eq(99L), eq("source-sha"), eq(Constants.CommitBuildState.PENDING), Mockito.any()))
                .thenReturn(createdPending);

        SCMRevision revision = mrRevision(123L, "fork/project", "feature-branch", "source-sha");
        CommitStatus pending = new CommitStatus();
        pending.setName("jenkinsci/mr-head");
        pending.setTargetUrl("https://jenkins.example/job/project/job/MR-123/");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.PENDING, pending, revision);

        assertThat(GitLabPipelineStatusNotifier.trackedMergeRequestStatusCount(), is(1));

        GitLabPipelineStatusNotifier.MergeRequestStatusKey key = new GitLabPipelineStatusNotifier.MergeRequestStatusKey(
                "https://gitlab.example.com", "target/project", 123L, "source-sha", "jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.cancelTrackedPendingStatus(
                api,
                key,
                "source-sha",
                "jenkinsci/mr-head",
                "https://jenkins.example/job/project/job/MR-123/",
                "MR-123: Build canceled while queued.");

        ArgumentCaptor<CommitStatus> cancelCaptor = ArgumentCaptor.forClass(CommitStatus.class);
        Mockito.verify(commitsApi)
                .addCommitStatus(
                        eq(99L), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), cancelCaptor.capture());
        assertThat(cancelCaptor.getValue().getPipelineId(), is(100L));
        assertThat(cancelCaptor.getValue().getRef(), is("feature-branch"));
        assertThat(GitLabPipelineStatusNotifier.trackedMergeRequestStatusCount(), is(0));
    }

    private static MergeRequestSCMRevision mrRevision(
            long mrIid, String originProjectPath, String sourceBranch, String sourceSha) {
        BranchSCMHead targetHead = new BranchSCMHead("main");
        MergeRequestSCMHead head = new MergeRequestSCMHead(
                "MR-" + mrIid,
                mrIid,
                targetHead,
                ChangeRequestCheckoutStrategy.HEAD,
                null,
                null,
                originProjectPath,
                sourceBranch,
                null);
        return new MergeRequestSCMRevision(
                head,
                new BranchSCMRevision(targetHead, "target-sha"),
                new BranchSCMRevision(new BranchSCMHead(sourceBranch), sourceSha));
    }

    private static Pipeline pipeline(Long id, Long projectId, String sha, String ref, String source) {
        Pipeline p = new Pipeline();
        p.setId(id);
        p.setProjectId(projectId);
        p.setSha(sha);
        p.setRef(ref);
        p.setSource(source);
        return p;
    }

    @SuppressWarnings("unchecked")
    private static Pager<Pipeline> pagerOf(List<Pipeline> items) {
        return items.isEmpty() ? pagerOfPages() : pagerOfPages(items);
    }

    @SafeVarargs
    @SuppressWarnings("unchecked")
    private static Pager<Pipeline> pagerOfPages(List<Pipeline>... pages) {
        Pager<Pipeline> pager = Mockito.mock(Pager.class);
        Iterator<List<Pipeline>> iterator = Arrays.asList(pages).iterator();
        Mockito.when(pager.hasNext()).thenAnswer(inv -> iterator.hasNext());
        Mockito.when(pager.next()).thenAnswer(inv -> iterator.next());
        return pager;
    }
}
