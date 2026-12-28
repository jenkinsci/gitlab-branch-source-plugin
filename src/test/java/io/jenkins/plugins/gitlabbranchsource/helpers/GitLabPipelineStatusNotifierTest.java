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
import org.junit.Test;
import org.mockito.Mockito;

public class GitLabPipelineStatusNotifierTest {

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
        Pager<Pipeline> pager = Mockito.mock(Pager.class);
        Mockito.when(pager.hasNext()).thenReturn(!items.isEmpty());
        Mockito.when(pager.next()).thenReturn(items);
        return pager;
    }
}
