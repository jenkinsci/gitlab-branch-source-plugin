package io.jenkins.plugins.gitlabbranchsource.helpers;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import io.jenkins.plugins.gitlabbranchsource.BranchSCMHead;
import io.jenkins.plugins.gitlabbranchsource.BranchSCMRevision;
import io.jenkins.plugins.gitlabbranchsource.GitLabSCMSourceContext;
import io.jenkins.plugins.gitlabbranchsource.MergeRequestSCMHead;
import io.jenkins.plugins.gitlabbranchsource.MergeRequestSCMRevision;
import jenkins.plugins.git.GitTagSCMHead;
import jenkins.plugins.git.GitTagSCMRevision;
import jenkins.scm.api.SCMRevision;
import jenkins.scm.api.mixin.ChangeRequestCheckoutStrategy;
import org.gitlab4j.api.CommitsApi;
import org.gitlab4j.api.GitLabApi;
import org.gitlab4j.api.GitLabApiException;
import org.gitlab4j.api.models.CommitStatus;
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

        assertThat(refName, is("refs/merge-requests/123/head"));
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
    public void should_send_mr_statuses_with_mr_ref_and_target_project() throws Exception {
        GitLabApi api = Mockito.mock(GitLabApi.class);
        CommitsApi commitsApi = Mockito.mock(CommitsApi.class);
        Mockito.when(api.getCommitsApi()).thenReturn(commitsApi);
        BranchSCMHead targetHead = new BranchSCMHead("target");
        for (ChangeRequestCheckoutStrategy strategy : ChangeRequestCheckoutStrategy.values()) {
            MergeRequestSCMHead head = new MergeRequestSCMHead(
                    "MR-123-" + strategy, 123, targetHead, strategy, null, null, null, null, null);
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
                assertThat(status.getPipelineId(), is((Long) null));
                Mockito.verify(commitsApi).addCommitStatus("target/project", "source-sha", state, status);
            }
        }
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
}
