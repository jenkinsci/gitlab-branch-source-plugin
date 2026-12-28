package io.jenkins.plugins.gitlabbranchsource.helpers;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

class GitLabPipelineStatusNotifierTest {

    @Test
    void should_set_branch_status_name() {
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
    void should_set_branch_status_name_withBuildStatusNameCustomPart() {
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
    void should_set_branch_status_name_withIgnoreTypeInStatusName() {
        GitLabSCMSourceContext sourceContext = new GitLabSCMSourceContext(null, null);
        sourceContext.withIgnoreTypeInStatusName(true);

        BranchSCMHead head = new BranchSCMHead("head");
        SCMRevision revision = new BranchSCMRevision(head, "hash");

        String statusName =
                GitLabPipelineStatusNotifier.getStatusName(sourceContext, null, revision, new hudson.EnvVars());

        assertThat(statusName, is(GitLabPipelineStatusNotifier.GITLAB_PIPELINE_STATUS_PREFIX));
    }

    @Test
    void should_set_merge_request_head_status_name() {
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
    void should_set_merge_request_merge_status_name() {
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
    void should_set_tag_status_name() {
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
    void should_set_branch_ref_name() {
        String branchName = "branch_name";
        BranchSCMHead head = new BranchSCMHead(branchName);
        SCMRevision revision = new BranchSCMRevision(head, "hash");

        String refName = GitLabPipelineStatusNotifier.getRevisionRef(revision);

        assertThat(refName, is(branchName));
    }

    @Test
    void should_set_merge_request_ref_name() {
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
    void should_set_tag_ref_name() {
        String tagName = "tagName";
        GitTagSCMHead head = new GitTagSCMHead(tagName, 0);
        SCMRevision revision = new GitTagSCMRevision(head, "tag-hash");

        String refName = GitLabPipelineStatusNotifier.getRevisionRef(revision);

        assertThat(refName, is(tagName));
    }

    @Test
    void should_route_mr_statuses_to_matching_merge_request_event_pipeline() throws Exception {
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
    void should_prefer_merge_request_event_pipeline_over_newer_branch_pipeline() {
        Pipeline branchPipeline = pipeline(600L, 42L, "source-sha", "source", "push");
        Pipeline mrPipeline = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");

        Pipeline selected = GitLabPipelineStatusNotifier.selectMergeRequestPipeline(
                Arrays.asList(branchPipeline, mrPipeline), "source-sha");

        assertThat(selected, is(mrPipeline));
    }

    @Test
    void should_select_newest_pipeline_within_same_tier() {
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
    void should_route_mr_status_to_existing_branch_push_pipeline() throws Exception {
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
    void should_route_fork_mr_status_to_fork_pipeline_project() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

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
    void should_fallback_to_source_project_and_branch_when_no_matching_pipeline_exists() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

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
    void should_use_mr_head_pipeline_when_pipeline_list_call_fails() throws Exception {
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
    void should_fallback_to_origin_project_path_when_mr_lookups_fail() throws Exception {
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
    void should_resolve_project_when_matching_pipeline_has_null_project_id() throws Exception {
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
    void should_send_branch_and_tag_statuses_with_original_refs() throws Exception {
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

    @Test
    void should_propagate_status_api_failure() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        CommitStatus status = new CommitStatus();
        SCMRevision revision = new BranchSCMRevision(new BranchSCMHead("branch"), "sha");
        Mockito.doThrow(new GitLabApiException("failure"))
                .when(commitsApi)
                .addCommitStatus("target/project", "sha", Constants.CommitBuildState.PENDING, status);

        assertThrows(
                GitLabApiException.class,
                () -> GitLabPipelineStatusNotifier.sendCommitStatus(
                        api, "target/project", "sha", Constants.CommitBuildState.PENDING, status, revision));
    }

    @Test
    void should_search_all_mr_pipeline_pages_for_older_revision_and_prefer_mr_event() throws Exception {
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
    void should_find_older_revision_pipeline_present_only_on_later_page() throws Exception {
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
    void should_cancel_owned_fallback_pending_status_when_mr_pipeline_appears_before_running() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        String jobUrl = "https://jenkins.example/job/project/job/MR-123/";
        String buildUrl = "https://jenkins.example/job/project/job/MR-123/1/display/redirect";

        Pipeline mrPipeline = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        mrPipeline.setStatus(PipelineStatus.RUNNING);
        Pipeline fallbackPipeline = pipeline(100L, 99L, "source-sha", "feature-branch", "external");
        fallbackPipeline.setStatus(PipelineStatus.PENDING);

        Pager<Pipeline> pager = pagerOf(Arrays.asList(mrPipeline, fallbackPipeline));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(pager);

        CommitStatus openPendingOn100 = new CommitStatus();
        openPendingOn100.setId(10L);
        openPendingOn100.setName("jenkinsci/mr-head");
        openPendingOn100.setPipelineId(100L);
        openPendingOn100.setStatus("pending");
        openPendingOn100.setTargetUrl(jobUrl);
        Mockito.when(commitsApi.getCommitStatuses(eq(99L), eq("source-sha"), Mockito.any(CommitStatusFilter.class)))
                .thenReturn(Collections.singletonList(openPendingOn100));

        SCMRevision revision = mrRevision(123L, "fork/project", "feature-branch", "source-sha");
        CommitStatus runningStatus = new CommitStatus();
        runningStatus.setName("jenkinsci/mr-head");
        runningStatus.setTargetUrl(buildUrl);

        GitLabPipelineStatusNotifier.sendCommitStatus(
                api,
                "target/project",
                "source-sha",
                Constants.CommitBuildState.RUNNING,
                runningStatus,
                revision,
                jobUrl);

        assertThat(runningStatus.getRef(), is("refs/merge-requests/123/head"));
        assertThat(runningStatus.getPipelineId(), is(500L));
        Mockito.verify(commitsApi)
                .addCommitStatus(42L, "source-sha", Constants.CommitBuildState.RUNNING, runningStatus);

        ArgumentCaptor<CommitStatus> cancelCaptor = ArgumentCaptor.forClass(CommitStatus.class);
        Mockito.verify(commitsApi)
                .addCommitStatus(
                        eq(99L), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), cancelCaptor.capture());
        assertThat(cancelCaptor.getValue().getRef(), is("feature-branch"));
        assertThat(cancelCaptor.getValue().getPipelineId(), is(100L));
        assertThat(cancelCaptor.getValue().getName(), is("jenkinsci/mr-head"));
        assertThat(cancelCaptor.getValue().getDescription(), is("Superseded by pipeline #500."));
    }

    @Test
    void should_not_cancel_other_pipelines_when_posting_pending() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline mrPipeline = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        mrPipeline.setStatus(PipelineStatus.RUNNING);
        Pipeline branchPipeline = pipeline(100L, 99L, "source-sha", "feature-branch", "external");
        branchPipeline.setStatus(PipelineStatus.RUNNING);
        Pager<Pipeline> pager = pagerOf(Arrays.asList(mrPipeline, branchPipeline));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(pager);

        SCMRevision revision = mrRevision(123L, "fork/project", "feature-branch", "source-sha");
        CommitStatus pending = new CommitStatus();
        pending.setName("jenkinsci/mr-head");
        pending.setTargetUrl("https://jenkins.example/job/project/job/MR-123/");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.PENDING, pending, revision);

        Mockito.verify(commitsApi, Mockito.never())
                .getCommitStatuses(Mockito.any(), Mockito.any(), Mockito.any(CommitStatusFilter.class));
        Mockito.verify(commitsApi, Mockito.never())
                .addCommitStatus(Mockito.any(), Mockito.any(), eq(Constants.CommitBuildState.CANCELED), Mockito.any());
    }

    @Test
    void should_reconcile_owned_older_pipeline_on_completion_and_query_once_per_project_ref() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        String buildUrl = "https://jenkins.example/job/project/job/MR-123/42/display/redirect";

        Pipeline newer505 = pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        newer505.setStatus(PipelineStatus.RUNNING);
        Pipeline older500 = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        older500.setStatus(PipelineStatus.RUNNING);
        Pipeline older495 = pipeline(495L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        older495.setStatus(PipelineStatus.RUNNING);
        Pipeline completed490 =
                pipeline(490L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        completed490.setStatus(PipelineStatus.SUCCESS);

        Pager<Pipeline> pager = pagerOf(Arrays.asList(newer505, older500, older495, completed490));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(pager);

        CommitStatus openOn500 = new CommitStatus();
        openOn500.setId(10L);
        openOn500.setName("jenkinsci/mr-head");
        openOn500.setPipelineId(500L);
        openOn500.setStatus("running");
        openOn500.setTargetUrl(buildUrl);

        CommitStatus alreadyDoneOn495 = new CommitStatus();
        alreadyDoneOn495.setId(9L);
        alreadyDoneOn495.setName("jenkinsci/mr-head");
        alreadyDoneOn495.setPipelineId(495L);
        alreadyDoneOn495.setStatus("success");
        alreadyDoneOn495.setTargetUrl(buildUrl);

        Mockito.when(commitsApi.getCommitStatuses(eq(42L), eq("source-sha"), Mockito.any(CommitStatusFilter.class)))
                .thenReturn(Arrays.asList(openOn500, alreadyDoneOn495));

        SCMRevision revision = mrRevision(123L, "target/project", "feature-branch", "source-sha");
        CommitStatus success = new CommitStatus();
        success.setName("jenkinsci/mr-head");
        success.setTargetUrl(buildUrl);

        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.SUCCESS, success, revision);

        // Must query (42L, refs/merge-requests/123/head) only ONCE for both older500 and older495, with all=true
        ArgumentCaptor<CommitStatusFilter> filterCaptor = ArgumentCaptor.forClass(CommitStatusFilter.class);
        Mockito.verify(commitsApi, Mockito.times(1))
                .getCommitStatuses(eq(42L), eq("source-sha"), filterCaptor.capture());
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

        // Posts SUCCESS to primary #505 and owned open #500 (not already-done #495 or completed #490)
        ArgumentCaptor<CommitStatus> captor = ArgumentCaptor.forClass(CommitStatus.class);
        Mockito.verify(commitsApi, Mockito.times(2))
                .addCommitStatus(eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.SUCCESS), captor.capture());
        assertThat(captor.getAllValues().get(0).getPipelineId(), is(505L));
        assertThat(captor.getAllValues().get(1).getPipelineId(), is(500L));
    }

    @Test
    void should_not_reconcile_shared_branch_pipeline_overwritten_by_another_mr() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        String mrAJobUrl = "https://jenkins.example/job/project/job/MR-123/";
        String mrABuildUrl = "https://jenkins.example/job/project/job/MR-123/1/display/redirect";
        String mrBBuildUrl = "https://jenkins.example/job/project/job/MR-456/7/display/redirect";

        // MR A switches to its MR pipeline #505 while shared branch pipeline #100 now has MR B's running status
        Pipeline mrAPipeline = pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        mrAPipeline.setStatus(PipelineStatus.RUNNING);
        Pipeline sharedBranchPipeline = pipeline(100L, 42L, "source-sha", "shared-branch", "push");
        sharedBranchPipeline.setStatus(PipelineStatus.RUNNING);

        Pager<Pipeline> mrAPager = pagerOf(Arrays.asList(mrAPipeline, sharedBranchPipeline));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(mrAPager);

        // History on #100: MR A posted PENDING (id=10), then MR B posted RUNNING (id=20)
        CommitStatus mrAPending = new CommitStatus();
        mrAPending.setId(10L);
        mrAPending.setName("jenkinsci/mr-head");
        mrAPending.setPipelineId(100L);
        mrAPending.setStatus("pending");
        mrAPending.setTargetUrl(mrAJobUrl);

        CommitStatus mrBRunning = new CommitStatus();
        mrBRunning.setId(20L);
        mrBRunning.setName("jenkinsci/mr-head");
        mrBRunning.setPipelineId(100L);
        mrBRunning.setStatus("running");
        mrBRunning.setTargetUrl(mrBBuildUrl);

        Mockito.when(commitsApi.getCommitStatuses(eq(42L), eq("source-sha"), Mockito.any(CommitStatusFilter.class)))
                .thenReturn(Arrays.asList(mrAPending, mrBRunning));

        SCMRevision mrARevision = mrRevision(123L, "target/project", "shared-branch", "source-sha");
        CommitStatus mrARunning = new CommitStatus();
        mrARunning.setName("jenkinsci/mr-head");
        mrARunning.setTargetUrl(mrABuildUrl);

        GitLabPipelineStatusNotifier.sendCommitStatus(
                api,
                "target/project",
                "source-sha",
                Constants.CommitBuildState.RUNNING,
                mrARunning,
                mrARevision,
                mrAJobUrl);

        // Only MR A's pipeline #505 is updated; MR B's live status on #100 is untouched
        Mockito.verify(commitsApi, Mockito.times(1))
                .addCommitStatus(eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.RUNNING), Mockito.any());
        Mockito.verify(commitsApi, Mockito.never())
                .addCommitStatus(
                        Mockito.any(), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), Mockito.any());
    }

    @Test
    void should_handle_wrapped_paged_status_lookup_error_during_reconciliation() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline newer505 = pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        newer505.setStatus(PipelineStatus.RUNNING);
        Pipeline older500 = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        older500.setStatus(PipelineStatus.RUNNING);

        Pager<Pipeline> pager = pagerOf(Arrays.asList(newer505, older500));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(pager);

        // Pager.all() inside getCommitStatuses wraps later-page GitLabApiException in RuntimeException
        Mockito.when(commitsApi.getCommitStatuses(eq(42L), eq("source-sha"), Mockito.any(CommitStatusFilter.class)))
                .thenThrow(new RuntimeException(new GitLabApiException("page 2 error")));

        SCMRevision revision = mrRevision(123L, "target/project", "feature-branch", "source-sha");
        CommitStatus success = new CommitStatus();
        success.setName("jenkinsci/mr-head");
        success.setTargetUrl("https://jenkins.example/job/project/job/MR-123/1/display/redirect");

        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.SUCCESS, success, revision);

        assertThat(success.getPipelineId(), is(505L));
        Mockito.verify(commitsApi, Mockito.times(1))
                .addCommitStatus(eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.SUCCESS), Mockito.any());
    }

    @Test
    void should_not_fail_primary_status_when_reconciling_superseded_pipeline_fails() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        String buildUrl = "https://jenkins.example/job/project/job/MR-123/1/display/redirect";
        Pipeline newer505 = pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        newer505.setStatus(PipelineStatus.RUNNING);
        Pipeline older500 = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        older500.setStatus(PipelineStatus.RUNNING);

        Pager<Pipeline> pager = pagerOf(Arrays.asList(newer505, older500));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(pager);

        CommitStatus openOn500 = new CommitStatus();
        openOn500.setId(10L);
        openOn500.setName("jenkinsci/mr-head");
        openOn500.setPipelineId(500L);
        openOn500.setStatus("running");
        openOn500.setTargetUrl(buildUrl);
        Mockito.when(commitsApi.getCommitStatuses(eq(42L), eq("source-sha"), Mockito.any(CommitStatusFilter.class)))
                .thenReturn(Collections.singletonList(openOn500));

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
        CommitStatus success = new CommitStatus();
        success.setName("jenkinsci/mr-head");
        success.setTargetUrl(buildUrl);

        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.SUCCESS, success, revision);
        assertThat(success.getPipelineId(), is(505L));
        ArgumentCaptor<CommitStatus> captor = ArgumentCaptor.forClass(CommitStatus.class);
        Mockito.verify(commitsApi, Mockito.times(2))
                .addCommitStatus(eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.SUCCESS), captor.capture());
        assertThat(captor.getAllValues().get(0).getPipelineId(), is(505L));
        assertThat(captor.getAllValues().get(1).getPipelineId(), is(500L));
    }

    @Test
    void should_still_reconcile_superseded_pipeline_when_primary_cannot_transition() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        String jobUrl = "https://jenkins.example/job/project/job/MR-123/";
        String buildUrl = "https://jenkins.example/job/project/job/MR-123/1/display/redirect";

        Pipeline mrPipeline = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        mrPipeline.setStatus(PipelineStatus.RUNNING);
        Pipeline fallbackPipeline = pipeline(100L, 99L, "source-sha", "feature-branch", "external");
        fallbackPipeline.setStatus(PipelineStatus.PENDING);

        Pager<Pipeline> pager = pagerOf(Arrays.asList(mrPipeline, fallbackPipeline));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(pager);

        // Primary onCheckout RUNNING -> RUNNING returns "Cannot transition status"
        Mockito.doThrow(new GitLabApiException("Cannot transition status via :run from :running", 400))
                .when(commitsApi)
                .addCommitStatus(eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.RUNNING), Mockito.any());

        CommitStatus openPendingOn100 = new CommitStatus();
        openPendingOn100.setId(10L);
        openPendingOn100.setName("jenkinsci/mr-head");
        openPendingOn100.setPipelineId(100L);
        openPendingOn100.setStatus("pending");
        openPendingOn100.setTargetUrl(jobUrl);
        Mockito.when(commitsApi.getCommitStatuses(eq(99L), eq("source-sha"), Mockito.any(CommitStatusFilter.class)))
                .thenReturn(Collections.singletonList(openPendingOn100));

        SCMRevision revision = mrRevision(123L, "fork/project", "feature-branch", "source-sha");
        CommitStatus running = new CommitStatus();
        running.setName("jenkinsci/mr-head");
        running.setTargetUrl(buildUrl);

        assertThrows(
                GitLabApiException.class,
                () -> GitLabPipelineStatusNotifier.sendCommitStatus(
                        api,
                        "target/project",
                        "source-sha",
                        Constants.CommitBuildState.RUNNING,
                        running,
                        revision,
                        jobUrl));

        ArgumentCaptor<CommitStatus> cancelCaptor = ArgumentCaptor.forClass(CommitStatus.class);
        Mockito.verify(commitsApi)
                .addCommitStatus(
                        eq(99L), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), cancelCaptor.capture());
        assertThat(cancelCaptor.getValue().getPipelineId(), is(100L));
        assertThat(cancelCaptor.getValue().getRef(), is("feature-branch"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void should_use_first_page_match_when_later_mr_pipeline_page_fails() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline page1Mr = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pager<Pipeline> failingPager = Mockito.mock(Pager.class);
        Mockito.when(failingPager.hasNext()).thenReturn(true, true);
        Mockito.when(failingPager.next())
                .thenReturn(Collections.singletonList(page1Mr))
                .thenThrow(new RuntimeException(new GitLabApiException("page 2 error")));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(failingPager);

        SCMRevision revision = mrRevision(123L, "target/project", "feature-branch", "source-sha");
        CommitStatus status = new CommitStatus();
        status.setName("jenkinsci/mr-head");
        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.SUCCESS, status, revision);

        assertThat(status.getRef(), is("refs/merge-requests/123/head"));
        assertThat(status.getPipelineId(), is(500L));
        Mockito.verify(commitsApi).addCommitStatus(42L, "source-sha", Constants.CommitBuildState.SUCCESS, status);
    }

    @Test
    void should_resolve_branch_pipeline_with_null_project_id_and_avoid_self_cancel_when_pipeline_id_unknown()
            throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        String buildUrl = "https://jenkins.example/job/project/job/MR-123/1/display/redirect";
        // Selected MR pipeline has null id and null projectId (uses String "target/project"),
        // while another pipeline on the same ref has Long projectId 42L and id 500L.
        Pipeline selectedNoId =
                pipeline(null, null, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pipeline sameRefOther = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "external");
        sameRefOther.setStatus(PipelineStatus.RUNNING);
        Pipeline nullProjBranch = pipeline(100L, null, "source-sha", "feature-branch", "external");
        nullProjBranch.setStatus(PipelineStatus.PENDING);

        Pager<Pipeline> pager = pagerOf(Arrays.asList(selectedNoId, sameRefOther, nullProjBranch));
        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenReturn(pager);

        MergeRequest mr = new MergeRequest();
        mr.setSourceProjectId(99L);
        Mockito.when(mrApi.getMergeRequest("target/project", 123L)).thenReturn(mr);

        CommitStatus openOnBranch = new CommitStatus();
        openOnBranch.setId(5L);
        openOnBranch.setName("jenkinsci/mr-head");
        openOnBranch.setPipelineId(100L);
        openOnBranch.setStatus("pending");
        openOnBranch.setTargetUrl(buildUrl);
        Mockito.when(commitsApi.getCommitStatuses(eq(99L), eq("source-sha"), Mockito.any(CommitStatusFilter.class)))
                .thenReturn(Collections.singletonList(openOnBranch));

        SCMRevision revision = mrRevision(123L, "fork/project", "feature-branch", "source-sha");
        CommitStatus running = new CommitStatus();
        running.setName("jenkinsci/mr-head");
        running.setTargetUrl(buildUrl);

        GitLabPipelineStatusNotifier.sendCommitStatus(
                api, "target/project", "source-sha", Constants.CommitBuildState.RUNNING, running, revision);

        // Primary posted to "target/project"; same-ref #500 skipped when postedPipelineId==null;
        // branch pipeline #100 with null projectId resolved via getMergeRequest to sourceProjectId=99L and canceled.
        Mockito.verify(commitsApi)
                .addCommitStatus("target/project", "source-sha", Constants.CommitBuildState.RUNNING, running);
        Mockito.verify(commitsApi, Mockito.never())
                .addCommitStatus(eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), Mockito.any());
        Mockito.verify(commitsApi)
                .addCommitStatus(eq(99L), eq("source-sha"), eq(Constants.CommitBuildState.CANCELED), Mockito.any());
    }

    @Test
    void should_drop_obsolete_queued_notification_stalled_during_mr_lookup_and_serialize_stream() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        MergeRequestApi mrApi = Mockito.mock(MergeRequestApi.class);
        Mockito.when(api.getGitLabServerUrl()).thenReturn("https://gitlab.example.com");
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        Mockito.when(api.getMergeRequestApi()).thenReturn(mrApi);

        Pipeline older500 = pipeline(500L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");
        Pipeline newer505 = pipeline(505L, 42L, "source-sha", "refs/merge-requests/123/head", "merge_request_event");

        CountDownLatch lookupEntered = new CountDownLatch(1);
        CountDownLatch allowLookupToFinish = new CountDownLatch(1);
        AtomicBoolean nonceStillValid = new AtomicBoolean(true);

        Mockito.when(mrApi.getMergeRequestPipelines(eq("target/project"), eq(123L), anyInt()))
                .thenAnswer(inv -> {
                    lookupEntered.countDown();
                    assertThat(allowLookupToFinish.await(5, TimeUnit.SECONDS), is(true));
                    return pagerOf(Collections.singletonList(older500));
                })
                .thenAnswer(inv -> pagerOf(Arrays.asList(newer505, older500)));

        SCMRevision revision = mrRevision(123L, "target/project", "feature-branch", "source-sha");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // 1. Queued callback enters MR lookup for #500 and stalls
            Future<Boolean> pendingFuture = pool.submit(() -> {
                CommitStatus pending = new CommitStatus();
                pending.setName("jenkinsci/mr-head");
                pending.setTargetUrl("https://jenkins.example/job/project/job/MR-123/");
                return GitLabPipelineStatusNotifier.sendCommitStatus(
                        api,
                        "target/project",
                        "source-sha",
                        Constants.CommitBuildState.PENDING,
                        pending,
                        revision,
                        "https://jenkins.example/job/project/job/MR-123/",
                        nonceStillValid::get);
            });
            assertThat(lookupEntered.await(5, TimeUnit.SECONDS), is(true));

            // 2. Build starts (invalidating queued nonce) and enters sendCommitStatus (waits on stream lock)
            nonceStillValid.set(false);
            Future<Boolean> runningFuture = pool.submit(() -> {
                CommitStatus running = new CommitStatus();
                running.setName("jenkinsci/mr-head");
                running.setTargetUrl("https://jenkins.example/job/project/job/MR-123/1/display/redirect");
                return GitLabPipelineStatusNotifier.sendCommitStatus(
                        api,
                        "target/project",
                        "source-sha",
                        Constants.CommitBuildState.RUNNING,
                        running,
                        revision,
                        "https://jenkins.example/job/project/job/MR-123/",
                        null);
            });

            // 3. Unblock stalled lookup: queued callback re-checks nonce before posting and drops without posting #500;
            //    RUNNING then proceeds to post to #505, and the temporary lock entry is cleaned up immediately.
            allowLookupToFinish.countDown();
            assertThat(pendingFuture.get(5, TimeUnit.SECONDS), is(false));
            assertThat(runningFuture.get(5, TimeUnit.SECONDS), is(true));

            Mockito.verify(commitsApi, Mockito.never())
                    .addCommitStatus(
                            Mockito.any(), eq("source-sha"), eq(Constants.CommitBuildState.PENDING), Mockito.any());
            ArgumentCaptor<CommitStatus> runningCaptor = ArgumentCaptor.forClass(CommitStatus.class);
            Mockito.verify(commitsApi, Mockito.times(1))
                    .addCommitStatus(
                            eq(42L), eq("source-sha"), eq(Constants.CommitBuildState.RUNNING), runningCaptor.capture());
            assertThat(runningCaptor.getValue().getPipelineId(), is(505L));
            assertThat(GitLabPipelineStatusNotifier.activeStatusLockCount(), is(0));
        } finally {
            pool.shutdownNow();
        }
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
