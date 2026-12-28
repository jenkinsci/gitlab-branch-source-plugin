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
import org.gitlab4j.api.models.MergeRequest;
import org.gitlab4j.api.models.Pipeline;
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
