package io.jenkins.plugins.gitlabbranchsource.helpers;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.EnvVars;
import hudson.Extension;
import hudson.ExtensionList;
import hudson.FilePath;
import hudson.model.Computer;
import hudson.model.ItemGroup;
import hudson.model.Job;
import hudson.model.Node;
import hudson.model.Queue;
import hudson.model.Result;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.model.listeners.RunListener;
import hudson.model.listeners.SCMListener;
import hudson.model.queue.QueueListener;
import hudson.model.queue.Tasks;
import hudson.scm.SCM;
import hudson.scm.SCMRevisionState;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.util.LogTaskListener;
import io.jenkins.plugins.gitlabbranchsource.BranchSCMHead;
import io.jenkins.plugins.gitlabbranchsource.BranchSCMRevision;
import io.jenkins.plugins.gitlabbranchsource.GitLabSCMSource;
import io.jenkins.plugins.gitlabbranchsource.GitLabSCMSourceContext;
import io.jenkins.plugins.gitlabbranchsource.GitLabTagSCMHead;
import io.jenkins.plugins.gitlabbranchsource.MergeRequestSCMHead;
import io.jenkins.plugins.gitlabbranchsource.MergeRequestSCMRevision;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.branch.MultiBranchProject;
import jenkins.plugins.git.GitTagSCMRevision;
import jenkins.scm.api.SCMHead;
import jenkins.scm.api.SCMHeadObserver;
import jenkins.scm.api.SCMRevision;
import jenkins.scm.api.SCMRevisionAction;
import jenkins.scm.api.SCMSource;
import jenkins.scm.impl.NullSCMSource;
import org.gitlab4j.api.Constants;
import org.gitlab4j.api.GitLabApi;
import org.gitlab4j.api.GitLabApiException;
import org.gitlab4j.api.Pager;
import org.gitlab4j.api.models.CommitStatus;
import org.gitlab4j.api.models.CommitStatusFilter;
import org.gitlab4j.api.models.MergeRequest;
import org.gitlab4j.api.models.Pipeline;
import org.gitlab4j.api.models.PipelineStatus;
import org.jenkinsci.plugins.displayurlapi.DisplayURLProvider;

/**
 * Publishes Build-Status to GitLab using separate threads so it does not block
 * while sending
 * messages TODO: Multi-Threading is easy to get wrong and wreak havoc. Check if
 * there is no better
 * way to do this built into Jenkins
 */
public class GitLabPipelineStatusNotifier {

    public static final Logger LOGGER = Logger.getLogger(GitLabPipelineStatusNotifier.class.getName());

    static final String GITLAB_PIPELINE_STATUS_PREFIX = "jenkinsci";

    static final String GITLAB_PIPELINE_STATUS_DELIMITER = "/";

    static final String MERGE_REQUEST_EVENT_PIPELINE_SOURCE = "merge_request_event";

    static final String MERGE_REQUEST_REF_PREFIX = "refs/merge-requests/";

    private static final int MR_PIPELINES_PAGE_SIZE = 100;

    /**
     * Pure ref-counted per-stream locks keyed by
     * {@code (serverUrl, projectPath, mrIid, hash, statusName)}. Entries exist only while at least
     * one notification for that stream is actively executing and are removed immediately on release.
     */
    private static final Map<StatusStreamKey, LockRef> STATUS_STREAM_LOCKS = new HashMap<>();

    private static final class LockRef {
        private int inUseCount;
    }

    private static LockRef acquireStatusLock(StatusStreamKey key) {
        synchronized (STATUS_STREAM_LOCKS) {
            LockRef lock = STATUS_STREAM_LOCKS.computeIfAbsent(key, k -> new LockRef());
            lock.inUseCount++;
            return lock;
        }
    }

    private static void releaseStatusLock(StatusStreamKey key, LockRef lock) {
        synchronized (STATUS_STREAM_LOCKS) {
            lock.inUseCount--;
            if (lock.inUseCount == 0) {
                STATUS_STREAM_LOCKS.remove(key, lock);
            }
        }
    }

    static int activeStatusLockCount() {
        synchronized (STATUS_STREAM_LOCKS) {
            return STATUS_STREAM_LOCKS.size();
        }
    }

    private static String getRootUrl(Run<?, ?> build) {
        try {
            return DisplayURLProvider.get().getRunURL(build);
        } catch (IllegalStateException e) {
            return "";
        }
    }

    private static String getJobUrl(Job<?, ?> job) {
        try {
            return DisplayURLProvider.get().getJobURL(job);
        } catch (IllegalStateException e) {
            return "";
        }
    }

    private static GitLabSCMSourceContext getSourceContext(Run<?, ?> build, GitLabSCMSource source) {
        return new GitLabSCMSourceContext(null, SCMHeadObserver.none()).withTraits((source.getTraits()));
    }

    static GitLabSCMSource getSource(Run<?, ?> build) {
        final SCMSource s = SCMSource.SourceByItem.findSource(build.getParent());
        if (s instanceof GitLabSCMSource) {
            return (GitLabSCMSource) s;
        }
        if (s instanceof NullSCMSource) {
            return getOrphanedSource(build);
        }
        return null;
    }

    /**
     * Recovers the source of a build whose branch job was orphaned while the build ran, for
     * example because the branch was deleted or because a merge request was opened for it while
     * branch discovery excludes branches that are also filed as merge requests. Orphaning replaces
     * the job's {@code Branch} with a {@code Branch.Dead} whose source id is the
     * {@link NullSCMSource}, so a lookup by job no longer finds the GitLab source. The build itself
     * still records the id of the source it was created from in its {@link SCMRevisionAction}, and
     * that source is normally still configured on the parent project. Returns null when the build
     * carries no such id or the source is gone from the project.
     */
    private static GitLabSCMSource getOrphanedSource(Run<?, ?> build) {
        final MultiBranchProject<?, ?> project = getMultiBranchProject(build.getParent());
        if (project == null) {
            return null;
        }
        for (SCMRevisionAction action : build.getActions(SCMRevisionAction.class)) {
            if (action.getSourceId() == null) {
                continue;
            }
            final SCMSource original = project.getSCMSource(action.getSourceId());
            if (original instanceof GitLabSCMSource) {
                return (GitLabSCMSource) original;
            }
        }
        return null;
    }

    private static MultiBranchProject<?, ?> getMultiBranchProject(Job<?, ?> job) {
        final ItemGroup<?> parent = job.getParent();
        return parent instanceof MultiBranchProject ? (MultiBranchProject<?, ?>) parent : null;
    }

    /**
     * A dead branch keeps its head, and only this plugin creates these head types, so the head
     * tells which SCM the orphaned job belonged to even after its source id is gone.
     */
    private static boolean isOrphanedGitLabJob(Job<?, ?> job) {
        return SCMSource.SourceByItem.findSource(job) instanceof NullSCMSource
                && isGitLabHead(SCMHead.HeadByItem.findHead(job));
    }

    private static boolean isGitLabHead(SCMHead head) {
        return head instanceof BranchSCMHead || head instanceof MergeRequestSCMHead || head instanceof GitLabTagSCMHead;
    }

    private static void warnUnresolvedStatus(Run<?, ?> build, TaskListener listener) {
        final String message = String.format(
                "[GitLab Pipeline Status] Cannot notify GitLab of the result of %s: the job was orphaned "
                        + "while the build ran and the build records no revision from a configured GitLab "
                        + "source. A pending or running commit status posted for this build stays unresolved.",
                build.getFullDisplayName());
        LOGGER.log(Level.WARNING, message);
        listener.getLogger().println(message);
    }

    private static String getStatusName(
            final GitLabSCMSourceContext sourceContext,
            final Run<?, ?> build,
            @NonNull EnvVars envVars,
            final SCMRevision revision) {
        return getStatusName(sourceContext, build.getFullDisplayName(), revision, envVars);
    }

    private static String getStatusName(
            final GitLabSCMSourceContext sourceContext,
            final Job<?, ?> job,
            @NonNull EnvVars envVars,
            final SCMRevision revision) {
        return getStatusName(sourceContext, job.getFullDisplayName(), revision, envVars);
    }

    static String getStatusName(
            final GitLabSCMSourceContext sourceContext,
            final String fullDisplayName,
            final SCMRevision revision,
            @NonNull EnvVars envVars) {
        final String type;
        if (revision instanceof BranchSCMRevision) {
            type = "branch";
        } else if (revision instanceof MergeRequestSCMRevision) {
            type = getMrBuildName((MergeRequestSCMRevision) revision);
        } else if (revision instanceof GitTagSCMRevision) {
            type = "tag";
        } else {
            type = "UNKNOWN";
            LOGGER.log(
                    Level.WARNING,
                    () -> "Unknown SCMRevision implementation "
                            + revision.getClass().getName() + ", append" + type + " to status name");
        }

        // Some comments regarding this implementation :
        // Old code was :
        // GITLAB_PIPELINE_STATUS_PREFIX + GITLAB_PIPELINE_STATUS_DELIMITER + (optional:
        // pipelinePrefix + GITLAB_PIPELINE_STATUS_DELIMITER) + type
        // New implementation:
        // 1- BuildStatusNameCustomPart empty : use default
        // GITLAB_PIPELINE_STATUS_PREFIX
        // 2- else: depending on BuildStatusNameOverwrite : use
        // BuildStatusNameCustomPart appended to GITLAB_PIPELINE_STATUS_PREFIX or use it
        // as is
        // 3- add type only if required (no ignoreTypeInStatusName)

        String pipelinePrefix = sourceContext.getBuildStatusNameCustomPart().trim();
        if (!pipelinePrefix.isEmpty()) {
            pipelinePrefix = envVars.expand(pipelinePrefix);
            if (!sourceContext.getBuildStatusNameOverwrite()) {
                pipelinePrefix = GITLAB_PIPELINE_STATUS_PREFIX + GITLAB_PIPELINE_STATUS_DELIMITER + pipelinePrefix;
            }
        } else {
            pipelinePrefix = GITLAB_PIPELINE_STATUS_PREFIX;
        }
        if (!sourceContext.getIgnoreTypeInStatusName()) {
            pipelinePrefix = pipelinePrefix + GITLAB_PIPELINE_STATUS_DELIMITER + type;
        }
        final String statusName = pipelinePrefix;
        LOGGER.log(Level.FINEST, () -> "Retrieved status name is: " + statusName);
        return statusName;
    }

    static String getRevisionRef(final SCMRevision revision) {
        final String refName;
        if (revision instanceof MergeRequestSCMRevision) {
            refName = ((MergeRequestSCMRevision) revision).getOrigin().getHead().getName();
        } else {
            refName = revision.getHead().getName();
        }
        LOGGER.log(Level.FINEST, () -> "Retrieved revision ref is: " + refName);
        return refName;
    }

    private static String getMrBuildName(final MergeRequestSCMRevision revision) {
        return (revision.isMerge() ? "mr-merge" : "mr-head");
    }

    /**
     * Log comment on Commits and Merge Requests upon build complete.
     */
    private static void logComment(Run<?, ?> build, TaskListener listener) {
        GitLabSCMSource source = getSource(build);
        if (source == null) {
            return;
        }
        final GitLabSCMSourceContext sourceContext = getSourceContext(build, source);
        if (!sourceContext.logCommentEnabled()) {
            return;
        }
        String url = getRootUrl(build);
        if (url.isEmpty()) {
            listener.getLogger()
                    .println("Can not determine Jenkins root URL. Comments are disabled until a root URL is"
                            + " configured in Jenkins global configuration.");
            return;
        }
        Result result = build.getResult();
        LOGGER.log(Level.FINE, String.format("Log Comment Result: %s", result));
        String note = "";
        String symbol = "";
        if (Result.SUCCESS.equals(result)) {
            if (!sourceContext.doLogSuccess()) {
                return;
            }
            symbol = ":heavy_check_mark: ";
            note = "The Jenkins CI build passed ";
        } else if (Result.UNSTABLE.equals(result)) {
            symbol = ":heavy_multiplication_x: ";
            note = "The Jenkins CI build failed ";
        } else if (Result.FAILURE.equals(result)) {
            symbol = ":heavy_multiplication_x: ";
            note = "The Jenkins CI build failed ";
        } else if (result != null) { // ABORTED, NOT_BUILT.
            symbol = ":no_entry_sign: ";
            note = "The Jenkins CI build aborted ";
        }
        String suffix = " - [Details](" + url + ")";
        SCMRevision revision = SCMRevisionAction.getRevision(source, build);
        try {
            GitLabApi gitLabApi =
                    GitLabHelper.apiBuilder(build.getParent(), source.getServerName(), source.getCredentialsId());
            String sudoUsername = sourceContext.getSudoUser();
            if (!sudoUsername.isEmpty()) {
                gitLabApi.sudo(sudoUsername);
            }
            try {
                EnvVars envVars = build.getEnvironment(listener);
                final String buildName = "**" + getStatusName(sourceContext, build, envVars, revision) + ":** ";
                final String hash;
                if (revision instanceof BranchSCMRevision) {
                    hash = ((BranchSCMRevision) revision).getHash();
                    gitLabApi
                            .getCommitsApi()
                            .addComment(source.getProjectPath(), hash, symbol + buildName + note + suffix);
                } else if (revision instanceof MergeRequestSCMRevision) {
                    MergeRequestSCMHead head = (MergeRequestSCMHead) revision.getHead();
                    gitLabApi
                            .getNotesApi()
                            .createMergeRequestNote(
                                    source.getProjectPath(),
                                    Long.valueOf(head.getId()),
                                    symbol + buildName + note + suffix,
                                    null,
                                    false);
                } else if (revision instanceof GitTagSCMRevision) {
                    hash = ((GitTagSCMRevision) revision).getHash();
                    gitLabApi
                            .getCommitsApi()
                            .addComment(source.getProjectPath(), hash, symbol + buildName + note + suffix);
                }
            } catch (IOException | InterruptedException e) {
                LOGGER.log(
                        Level.INFO,
                        "Could not send status notification for " + build.getFullDisplayName() + " to "
                                + source.getServerName(),
                        e);
            }
        } catch (GitLabApiException e) {
            LOGGER.log(Level.WARNING, "Exception caught:" + e, e);
        }
    }

    static void sendCommitStatus(
            GitLabApi gitLabApi,
            String projectPath,
            String hash,
            Constants.CommitBuildState state,
            CommitStatus status,
            SCMRevision revision)
            throws GitLabApiException {
        sendCommitStatus(gitLabApi, projectPath, hash, state, status, revision, null, null);
    }

    static void sendCommitStatus(
            GitLabApi gitLabApi,
            String projectPath,
            String hash,
            Constants.CommitBuildState state,
            CommitStatus status,
            SCMRevision revision,
            String ownerJobUrl)
            throws GitLabApiException {
        sendCommitStatus(gitLabApi, projectPath, hash, state, status, revision, ownerJobUrl, null);
    }

    static boolean sendCommitStatus(
            GitLabApi gitLabApi,
            String projectPath,
            String hash,
            Constants.CommitBuildState state,
            CommitStatus status,
            SCMRevision revision,
            String ownerJobUrl,
            BooleanSupplier shouldSend)
            throws GitLabApiException {
        if (!(revision instanceof MergeRequestSCMRevision)) {
            if (shouldSend != null && !shouldSend.getAsBoolean()) {
                return false;
            }
            status.setRef(getRevisionRef(revision));
            gitLabApi.getCommitsApi().addCommitStatus(projectPath, hash, state, status);
            return true;
        }
        return sendMergeRequestCommitStatus(
                gitLabApi,
                projectPath,
                hash,
                state,
                status,
                (MergeRequestSCMRevision) revision,
                ownerJobUrl,
                shouldSend);
    }

    /**
     * Routes a merge request commit status to an existing MR pipeline for {@code hash} when one
     * exists, and otherwise falls back to the source project and source branch.
     *
     * <p>GitLab only associates pipelines with a merge request when either
     * {@code source == merge_request_event} for that MR or {@code project == source_project} and
     * {@code ref == source_branch}. Unconditionally posting to {@code refs/merge-requests/<iid>/head}
     * when no MR pipeline exists causes GitLab to create an {@code external} pipeline that never
     * attaches to the MR. Looking up existing MR pipelines first attaches to {@code merge_request_event}
     * pipelines (in the target or fork project) as well as existing branch pipelines, while falling
     * back to {@code (sourceProjectId, sourceBranch)} preserves Jenkins-only and no-CI fork flows.
     *
     * <p>Routing, submission, and reconciliation are serialized per
     * {@code (serverUrl, projectPath, mrIid, hash, statusName)} using a temporary ref-counted lock
     * (removed immediately when idle), and {@code shouldSend} is checked both before pipeline lookup
     * and before posting so delayed queued callbacks cannot post {@code PENDING} after a build has
     * started or completed.
     *
     * <p>When multiple MR pipelines match {@code hash} during a {@code RUNNING} or terminal update
     * (for example, a {@code merge_request_event} pipeline appeared after an early fallback
     * {@code PENDING}, or a newer pipeline was triggered for the same SHA), any other potentially
     * nonterminal matching pipeline whose latest status for {@code status.getName()} is still
     * {@code pending}/{@code running} and owned by this build or job ({@code targetUrl}) is
     * reconciled statelessly from GitLab so superseded statuses are not stranded even across Jenkins
     * restarts.
     */
    private static boolean sendMergeRequestCommitStatus(
            GitLabApi gitLabApi,
            String projectPath,
            String hash,
            Constants.CommitBuildState state,
            CommitStatus status,
            MergeRequestSCMRevision revision,
            String ownerJobUrl,
            BooleanSupplier shouldSend)
            throws GitLabApiException {
        MergeRequestSCMHead mrHead = (MergeRequestSCMHead) revision.getHead();
        String sourceBranch = getRevisionRef(revision);
        Long mrIid = parseMergeRequestIid(mrHead);
        StatusStreamKey lockKey =
                new StatusStreamKey(normalizeServerUrl(gitLabApi), projectPath, mrIid, hash, status.getName());
        LockRef lock = acquireStatusLock(lockKey);

        synchronized (lock) {
            try {
                if (shouldSend != null && !shouldSend.getAsBoolean()) {
                    return false;
                }

                List<Pipeline> matchingPipelines = mrIid != null
                        ? findMatchingMergeRequestPipelines(gitLabApi, projectPath, mrIid, hash)
                        : Collections.emptyList();
                Pipeline matchingPipeline = selectMergeRequestPipeline(matchingPipelines, hash);

                MergeRequest mergeRequest = null;
                if (matchingPipeline == null && mrIid != null) {
                    mergeRequest = getMergeRequest(gitLabApi, projectPath, mrIid);
                    if (mergeRequest != null) {
                        Pipeline headPipeline = mergeRequest.getHeadPipeline();
                        if (isMatchingPipeline(headPipeline, hash)) {
                            matchingPipeline = headPipeline;
                        }
                    }
                }

                Object targetProject;
                if (matchingPipeline != null) {
                    targetProject = matchingPipeline.getProjectId();
                    if (targetProject == null) {
                        if (isMergeRequestRef(matchingPipeline.getRef())) {
                            targetProject = projectPath;
                        } else {
                            if (mergeRequest == null && mrIid != null) {
                                mergeRequest = getMergeRequest(gitLabApi, projectPath, mrIid);
                            }
                            targetProject = resolveFallbackProject(mergeRequest, mrHead, projectPath);
                        }
                    }
                    status.setRef(matchingPipeline.getRef());
                    status.setPipelineId(matchingPipeline.getId());
                } else {
                    targetProject = resolveFallbackProject(mergeRequest, mrHead, projectPath);
                    status.setRef(sourceBranch);
                    status.setPipelineId(null);
                }

                if (shouldSend != null && !shouldSend.getAsBoolean()) {
                    return false;
                }

                CommitStatus created;
                try {
                    created = gitLabApi.getCommitsApi().addCommitStatus(targetProject, hash, state, status);
                } catch (GitLabApiException e) {
                    if (isCannotTransitionStatus(e)) {
                        reconcileSupersededPipelines(
                                gitLabApi,
                                projectPath,
                                mrIid,
                                mrHead,
                                mergeRequest,
                                matchingPipelines,
                                hash,
                                state,
                                status,
                                ownerJobUrl,
                                status.getRef(),
                                status.getPipelineId());
                    }
                    throw e;
                }
                Long postedPipelineId = (created != null && created.getPipelineId() != null)
                        ? created.getPipelineId()
                        : status.getPipelineId();

                reconcileSupersededPipelines(
                        gitLabApi,
                        projectPath,
                        mrIid,
                        mrHead,
                        mergeRequest,
                        matchingPipelines,
                        hash,
                        state,
                        status,
                        ownerJobUrl,
                        status.getRef(),
                        postedPipelineId);
                return true;
            } finally {
                releaseStatusLock(lockKey, lock);
            }
        }
    }

    private static String normalizeServerUrl(GitLabApi gitLabApi) {
        String url = gitLabApi.getGitLabServerUrl();
        if (url == null) {
            return "";
        }
        String normalized = url.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static boolean isCannotTransitionStatus(GitLabApiException e) {
        String message = e.getMessage();
        return message != null && message.contains("Cannot transition status");
    }

    private static void reconcileSupersededPipelines(
            GitLabApi gitLabApi,
            String projectPath,
            Long mrIid,
            MergeRequestSCMHead mrHead,
            MergeRequest mergeRequest,
            List<Pipeline> matchingPipelines,
            String hash,
            Constants.CommitBuildState state,
            CommitStatus status,
            String ownerJobUrl,
            String postedRef,
            Long postedPipelineId) {
        if (state == Constants.CommitBuildState.PENDING || matchingPipelines.size() <= 1) {
            return;
        }
        String statusName = status.getName();
        if (statusName == null || statusName.isEmpty()) {
            return;
        }
        String currentTargetUrl = status.getTargetUrl();
        boolean hasOwnerIdentity = (currentTargetUrl != null && !currentTargetUrl.isEmpty())
                || (ownerJobUrl != null && !ownerJobUrl.isEmpty());
        if (!hasOwnerIdentity) {
            return;
        }

        boolean cancelSuperseded = (state == Constants.CommitBuildState.RUNNING);
        Constants.CommitBuildState reconcileState = cancelSuperseded ? Constants.CommitBuildState.CANCELED : state;
        String reconcileDescription = cancelSuperseded
                ? (postedPipelineId != null
                        ? "Superseded by pipeline #" + postedPipelineId + "."
                        : "Superseded by newer merge request pipeline.")
                : status.getDescription();
        Map<ProjectRefKey, List<CommitStatus>> statusesByProjectRef = new HashMap<>();
        Set<Long> visitedPipelineIds = new HashSet<>();
        MergeRequest resolvedMr = mergeRequest;
        boolean mrFetchAttempted = (mergeRequest != null);

        for (Pipeline candidate : matchingPipelines) {
            Long candidateId = candidate.getId();
            String candidateRef = candidate.getRef();
            if (candidateId == null || candidateRef == null || candidateRef.isEmpty()) {
                continue;
            }
            if (candidateId.equals(postedPipelineId) || !visitedPipelineIds.add(candidateId)) {
                continue;
            }
            if (postedPipelineId == null && candidateRef.equals(postedRef)) {
                continue;
            }
            if (!isPotentiallyNonTerminalPipeline(candidate)) {
                continue;
            }
            Object candidateProject = candidate.getProjectId();
            if (candidateProject == null) {
                if (isMergeRequestRef(candidateRef)) {
                    candidateProject = projectPath;
                } else {
                    if (!mrFetchAttempted && mrIid != null) {
                        mrFetchAttempted = true;
                        resolvedMr = getMergeRequest(gitLabApi, projectPath, mrIid);
                    }
                    candidateProject = resolveFallbackProject(resolvedMr, mrHead, projectPath);
                }
            }

            ProjectRefKey lookupKey = new ProjectRefKey(candidateProject, candidateRef);
            List<CommitStatus> statuses = statusesByProjectRef.computeIfAbsent(
                    lookupKey, k -> fetchCommitStatuses(gitLabApi, k.projectIdOrPath, hash, k.ref, statusName));
            CommitStatus latest = findLatestCommitStatusForPipeline(statuses, candidateId, statusName);
            if (latest == null
                    || latest.getStatus() == null
                    || !isOwnedByCurrentBuildOrJob(latest, currentTargetUrl, ownerJobUrl)
                    || !isOpenStatus(latest.getStatus())) {
                continue;
            }

            CommitStatus reconcileStatus =
                    copyStatusForPipeline(status, candidateRef, candidateId, reconcileState, reconcileDescription);
            try {
                gitLabApi.getCommitsApi().addCommitStatus(candidateProject, hash, reconcileState, reconcileStatus);
            } catch (GitLabApiException e) {
                LOGGER.log(
                        Level.FINE,
                        String.format(
                                "Could not update superseded MR commit status on project %s ref %s pipeline %s: %s",
                                candidateProject, candidateRef, candidateId, e.getMessage()),
                        e);
            }
        }
    }

    private static List<CommitStatus> fetchCommitStatuses(
            GitLabApi gitLabApi, Object projectIdOrPath, String hash, String ref, String statusName) {
        try {
            CommitStatusFilter filter =
                    new CommitStatusFilter().withRef(ref).withName(statusName).withAll(true);
            List<CommitStatus> statuses = gitLabApi.getCommitsApi().getCommitStatuses(projectIdOrPath, hash, filter);
            return statuses != null ? statuses : Collections.emptyList();
        } catch (GitLabApiException e) {
            LOGGER.log(
                    Level.FINE,
                    String.format(
                            "Could not inspect commit statuses on project %s ref %s: %s",
                            projectIdOrPath, ref, e.getMessage()),
                    e);
            return Collections.emptyList();
        } catch (RuntimeException e) {
            if (e.getCause() instanceof GitLabApiException || e.getCause() instanceof IOException) {
                LOGGER.log(
                        Level.FINE,
                        String.format(
                                "Could not fetch next page of commit statuses on project %s ref %s: %s",
                                projectIdOrPath, ref, e.getCause().getMessage()),
                        e);
                return Collections.emptyList();
            }
            throw e;
        }
    }

    private static CommitStatus findLatestCommitStatusForPipeline(
            List<CommitStatus> statuses, Long pipelineId, String statusName) {
        CommitStatus latest = null;
        for (CommitStatus cs : statuses) {
            if (cs == null || !statusName.equals(cs.getName()) || !pipelineId.equals(cs.getPipelineId())) {
                continue;
            }
            if (latest == null
                    || (cs.getId() != null && (latest.getId() == null || cs.getId() > latest.getId()))
                    || (cs.getId() == null && latest.getId() == null)) {
                latest = cs;
            }
        }
        return latest;
    }

    private static boolean isPotentiallyNonTerminalPipeline(Pipeline pipeline) {
        PipelineStatus status = pipeline.getStatus();
        if (status == null) {
            return true;
        }
        return status != PipelineStatus.SUCCESS
                && status != PipelineStatus.FAILED
                && status != PipelineStatus.CANCELED
                && status != PipelineStatus.SKIPPED;
    }

    private static boolean isOwnedByCurrentBuildOrJob(
            CommitStatus candidate, String currentTargetUrl, String ownerJobUrl) {
        String candidateUrl = candidate.getTargetUrl();
        if (candidateUrl == null || candidateUrl.isEmpty()) {
            return false;
        }
        return (currentTargetUrl != null && !currentTargetUrl.isEmpty() && currentTargetUrl.equals(candidateUrl))
                || (ownerJobUrl != null && !ownerJobUrl.isEmpty() && ownerJobUrl.equals(candidateUrl));
    }

    private static boolean isOpenStatus(String status) {
        return "pending".equalsIgnoreCase(status) || "running".equalsIgnoreCase(status);
    }

    private static CommitStatus copyStatusForPipeline(
            CommitStatus original, String ref, Long pipelineId, Constants.CommitBuildState state, String description) {
        CommitStatus copy = new CommitStatus();
        copy.setName(original.getName());
        copy.setTargetUrl(original.getTargetUrl());
        copy.setDescription(description);
        copy.setCoverage(original.getCoverage());
        copy.setAllowFailure(original.isAllowFailure());
        copy.setStatus(state.name());
        copy.setRef(ref);
        copy.setPipelineId(pipelineId);
        return copy;
    }

    private static Long parseMergeRequestIid(MergeRequestSCMHead mrHead) {
        try {
            long mrIid = Long.parseLong(mrHead.getId());
            if (mrIid <= 0) {
                LOGGER.log(Level.WARNING, "Invalid merge request IID: {0}", mrHead.getId());
                return null;
            }
            return mrIid;
        } catch (NumberFormatException e) {
            LOGGER.log(Level.WARNING, "Could not parse merge request IID: " + mrHead.getId(), e);
            return null;
        }
    }

    private static List<Pipeline> findMatchingMergeRequestPipelines(
            GitLabApi gitLabApi, String projectPath, Long mrIid, String hash) {
        List<Pipeline> matches = new ArrayList<>();
        try {
            Pager<Pipeline> pager =
                    gitLabApi.getMergeRequestApi().getMergeRequestPipelines(projectPath, mrIid, MR_PIPELINES_PAGE_SIZE);
            if (pager == null) {
                return matches;
            }
            while (pager.hasNext()) {
                List<Pipeline> page = pager.next();
                if (page == null) {
                    continue;
                }
                for (Pipeline candidate : page) {
                    if (isMatchingPipeline(candidate, hash)) {
                        matches.add(candidate);
                    }
                }
            }
            return matches;
        } catch (GitLabApiException e) {
            LOGGER.log(
                    Level.FINE,
                    String.format(
                            "Could not list merge request pipelines for %s!%d; falling back: %s",
                            projectPath, mrIid, e.getMessage()),
                    e);
            return matches;
        } catch (RuntimeException e) {
            if (e.getCause() instanceof GitLabApiException || e.getCause() instanceof IOException) {
                LOGGER.log(
                        Level.FINE,
                        String.format(
                                "Could not fetch next page of merge request pipelines for %s!%d; falling back: %s",
                                projectPath, mrIid, e.getCause().getMessage()),
                        e);
                return matches;
            }
            throw e;
        }
    }

    static Pipeline selectMergeRequestPipeline(List<Pipeline> pipelines, String hash) {
        if (pipelines == null || pipelines.isEmpty() || hash == null) {
            return null;
        }
        Pipeline best = null;
        for (Pipeline candidate : pipelines) {
            if (!isMatchingPipeline(candidate, hash)) {
                continue;
            }
            best = selectBetterPipeline(best, candidate);
        }
        return best;
    }

    private static Pipeline selectBetterPipeline(Pipeline currentBest, Pipeline candidate) {
        if (currentBest == null) {
            return candidate;
        }
        boolean bestIsMrEvent = isMergeRequestEventPipeline(currentBest);
        boolean candidateIsMrEvent = isMergeRequestEventPipeline(candidate);
        if (candidateIsMrEvent && !bestIsMrEvent) {
            return candidate;
        }
        if (candidateIsMrEvent == bestIsMrEvent && hasHigherId(candidate, currentBest)) {
            return candidate;
        }
        return currentBest;
    }

    private static final class StatusStreamKey {
        private final String serverUrl;
        private final String projectPath;
        private final Long mrIid;
        private final String hash;
        private final String statusName;

        private StatusStreamKey(String serverUrl, String projectPath, Long mrIid, String hash, String statusName) {
            this.serverUrl = serverUrl;
            this.projectPath = projectPath;
            this.mrIid = mrIid;
            this.hash = hash;
            this.statusName = statusName;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof StatusStreamKey)) {
                return false;
            }
            StatusStreamKey that = (StatusStreamKey) o;
            return Objects.equals(serverUrl, that.serverUrl)
                    && Objects.equals(projectPath, that.projectPath)
                    && Objects.equals(mrIid, that.mrIid)
                    && Objects.equals(hash, that.hash)
                    && Objects.equals(statusName, that.statusName);
        }

        @Override
        public int hashCode() {
            return Objects.hash(serverUrl, projectPath, mrIid, hash, statusName);
        }
    }

    private static final class ProjectRefKey {
        private final Object projectIdOrPath;
        private final String ref;

        private ProjectRefKey(Object projectIdOrPath, String ref) {
            this.projectIdOrPath = projectIdOrPath;
            this.ref = ref;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ProjectRefKey)) {
                return false;
            }
            ProjectRefKey that = (ProjectRefKey) o;
            return Objects.equals(projectIdOrPath, that.projectIdOrPath) && Objects.equals(ref, that.ref);
        }

        @Override
        public int hashCode() {
            return Objects.hash(projectIdOrPath, ref);
        }
    }

    private static boolean isMatchingPipeline(Pipeline pipeline, String hash) {
        return pipeline != null
                && hash != null
                && hash.equals(pipeline.getSha())
                && pipeline.getRef() != null
                && !pipeline.getRef().isEmpty();
    }

    private static boolean isMergeRequestEventPipeline(Pipeline pipeline) {
        if (MERGE_REQUEST_EVENT_PIPELINE_SOURCE.equals(pipeline.getSource())) {
            return true;
        }
        return pipeline.getSource() == null && isMergeRequestRef(pipeline.getRef());
    }

    private static boolean isMergeRequestRef(String ref) {
        return ref != null && ref.startsWith(MERGE_REQUEST_REF_PREFIX);
    }

    private static boolean hasHigherId(Pipeline candidate, Pipeline currentBest) {
        Long candidateId = candidate.getId();
        Long bestId = currentBest.getId();
        if (candidateId == null) {
            return false;
        }
        return bestId == null || candidateId > bestId;
    }

    private static MergeRequest getMergeRequest(GitLabApi gitLabApi, String projectPath, Long mrIid) {
        try {
            return gitLabApi.getMergeRequestApi().getMergeRequest(projectPath, mrIid);
        } catch (GitLabApiException e) {
            LOGGER.log(
                    Level.WARNING,
                    String.format("Could not fetch merge request %s!%d: %s", projectPath, mrIid, e.getMessage()));
            return null;
        }
    }

    private static Object resolveFallbackProject(
            MergeRequest mergeRequest, MergeRequestSCMHead mrHead, String projectPath) {
        if (mergeRequest != null && mergeRequest.getSourceProjectId() != null) {
            return mergeRequest.getSourceProjectId();
        }
        String originProjectPath = mrHead.getOriginProjectPath();
        if (originProjectPath != null && !originProjectPath.isEmpty()) {
            return originProjectPath;
        }
        return projectPath;
    }

    /**
     * Sends notifications to GitLab on Checkout (for the "In Progress" Status).
     */
    static void sendNotifications(Run<?, ?> build, TaskListener listener, Boolean useResult) {
        GitLabSCMSource source = getSource(build);
        if (source == null) {
            if (useResult && isOrphanedGitLabJob(build.getParent())) {
                warnUnresolvedStatus(build, listener);
            }
            return;
        }
        final GitLabSCMSourceContext sourceContext = getSourceContext(build, source);
        if (sourceContext.notificationsDisabled()) {
            return;
        }
        String url = getRootUrl(build);
        if (url.isEmpty()) {
            listener.getLogger()
                    .println(
                            "Can not determine Jenkins root URL. Commit status notifications are disabled until a root URL is"
                                    + " configured in Jenkins global configuration.");
            return;
        }
        Result result = null;
        if (useResult) {
            result = build.getResult();
            LOGGER.log(Level.FINE, String.format("Result: %s", result));
        }

        CommitStatus status = new CommitStatus();
        Constants.CommitBuildState state;
        status.setTargetUrl(url);

        if (Result.SUCCESS.equals(result)) {
            status.setDescription(build.toString() + ": This commit looks good.");
            status.setStatus("SUCCESS");
            state = Constants.CommitBuildState.SUCCESS;
        } else if (Result.UNSTABLE.equals(result)) {
            status.setDescription(build.toString() + ": This commit is unstable with partial failure.");
            if (sourceContext.getMarkUnstableAsSuccess()) {
                status.setStatus("SUCCESS");
                state = Constants.CommitBuildState.SUCCESS;
            } else {
                status.setStatus("FAILED");
                state = Constants.CommitBuildState.FAILED;
            }
        } else if (Result.FAILURE.equals(result)) {
            status.setDescription(build.toString() + ": There was a failure building this commit.");
            status.setStatus("FAILED");
            state = Constants.CommitBuildState.FAILED;
        } else if (result != null) { // ABORTED, NOT_BUILT.
            status.setDescription(build.toString() + ": Something is wrong with the build of this commit.");
            status.setStatus("CANCELED");
            state = Constants.CommitBuildState.CANCELED;
        } else {
            status.setDescription(build.toString() + ": Build started...");
            status.setStatus("RUNNING");
            state = Constants.CommitBuildState.RUNNING;
        }

        final SCMRevision revision = SCMRevisionAction.getRevision(source, build);
        String hash;
        if (revision instanceof BranchSCMRevision) {
            listener.getLogger()
                    .format(
                            "[GitLab Pipeline Status] Notifying branch build status: %s %s%n",
                            status.getStatus(), status.getDescription());
            hash = ((BranchSCMRevision) revision).getHash();
        } else if (revision instanceof MergeRequestSCMRevision) {
            listener.getLogger()
                    .format(
                            "[GitLab Pipeline Status] Notifying merge request build status: %s %s%n",
                            status.getStatus(), status.getDescription());
            hash = ((MergeRequestSCMRevision) revision).getOrigin().getHash();
        } else if (revision instanceof GitTagSCMRevision) {
            listener.getLogger()
                    .format(
                            "[GitLab Pipeline Status] Notifying tag build status: %s %s%n",
                            status.getStatus(), status.getDescription());
            hash = ((GitTagSCMRevision) revision).getHash();
        } else {
            return;
        }
        try {
            EnvVars envVars = build.getEnvironment(listener);
            status.setName(getStatusName(sourceContext, build, envVars, revision));

            final JobScheduledListener jsl =
                    ExtensionList.lookup(QueueListener.class).get(JobScheduledListener.class);
            if (jsl != null) {
                // we are setting the status, so don't let the queue listener background thread
                // change it to pending
                synchronized (jsl.resolving) {
                    jsl.resolving.remove(build.getParent());
                }
            }
            try {
                GitLabApi gitLabApi =
                        GitLabHelper.apiBuilder(build.getParent(), source.getServerName(), source.getCredentialsId());
                LOGGER.log(Level.FINE, String.format("Notifiying commit: %s", hash));

                sendCommitStatus(
                        gitLabApi,
                        source.getProjectPath(),
                        hash,
                        state,
                        status,
                        revision,
                        getJobUrl(build.getParent()));

                listener.getLogger().format("[GitLab Pipeline Status] Notified%n");
            } catch (GitLabApiException e) {
                if (!isCannotTransitionStatus(e)) {
                    LOGGER.log(Level.WARNING, String.format("Exception caught: %s", e.getMessage()));
                }
            }
        } catch (IOException | InterruptedException e) {
            LOGGER.log(
                    Level.INFO,
                    "Could not send status notification for " + build.getFullDisplayName() + " to "
                            + source.getServerName(),
                    e);
        }
    }

    @Extension
    public static class JobScheduledListener extends QueueListener {

        private final AtomicLong nonce = new AtomicLong();
        private final Map<Job, Long> resolving = new HashMap<>();

        /**
         * Manages the GitLab Commit Pending Status.
         */
        @Override
        public void onEnterWaiting(final Queue.WaitingItem wi) {
            if (!(wi.task instanceof Job)) {
                return;
            }
            final Job<?, ?> job = (Job) wi.task;
            LOGGER.log(Level.FINE, String.format("QueueListener: Waiting > %s", job.getFullDisplayName()));
            final SCMSource src = SCMSource.SourceByItem.findSource(job);
            if (!(src instanceof GitLabSCMSource)) {
                return;
            }
            final GitLabSCMSource source = (GitLabSCMSource) src;
            final GitLabSCMSourceContext sourceContext =
                    new GitLabSCMSourceContext(null, SCMHeadObserver.none()).withTraits((source.getTraits()));
            if (sourceContext.notificationsDisabled()) {
                return;
            }
            final SCMHead head = SCMHead.HeadByItem.findHead(job);
            if (head == null) {
                return;
            }
            final Long nonce = this.nonce.incrementAndGet();
            synchronized (resolving) {
                resolving.put(job, nonce);
            }
            // prevent delays in the queue when updating GitLab
            Computer.threadPoolForRemoting.submit(() -> {
                try (ACLContext ctx = ACL.as(Tasks.getAuthenticationOf(wi.task))) {
                    final TaskListener listener = new LogTaskListener(LOGGER, Level.INFO);
                    final SCMRevision revision = source.fetch(head, listener);
                    String hash;
                    final CommitStatus status = new CommitStatus();
                    if (revision instanceof BranchSCMRevision) {
                        LOGGER.log(Level.INFO, "Notifying branch pending build {0}", job.getFullName());
                        hash = ((BranchSCMRevision) revision).getHash();
                    } else if (revision instanceof MergeRequestSCMRevision) {
                        LOGGER.log(Level.INFO, "Notifying merge request pending build {0}", job.getFullName());
                        hash = ((MergeRequestSCMRevision) revision).getOrigin().getHash();
                    } else if (revision instanceof GitTagSCMRevision) {
                        LOGGER.log(Level.INFO, "Notifying tag pending build {0}", job.getFullName());
                        hash = ((GitTagSCMRevision) revision).getHash();
                    } else {
                        return;
                    }
                    Computer c = Computer.currentComputer();
                    Node n = c == null ? null : c.getNode();
                    EnvVars envVars = job.getEnvironment(n, listener);
                    status.setName(getStatusName(sourceContext, job, envVars, revision));

                    String url;
                    try {
                        url = DisplayURLProvider.get().getJobURL(job);
                    } catch (IllegalStateException e) {
                        // no root url defined, cannot notify, let's get out of here
                        return;
                    }
                    status.setTargetUrl(url);
                    status.setDescription(job.getFullName() + ": Build queued...");
                    status.setStatus("PENDING");

                    Constants.CommitBuildState state = Constants.CommitBuildState.PENDING;
                    try {
                        GitLabApi gitLabApi =
                                GitLabHelper.apiBuilder(job, source.getServerName(), source.getCredentialsId());

                        boolean notified = sendCommitStatus(
                                gitLabApi,
                                source.getProjectPath(),
                                hash,
                                state,
                                status,
                                revision,
                                url,
                                () -> isPendingNonceCurrent(job, nonce));

                        if (notified) {
                            LOGGER.log(Level.INFO, "{0} Notified", job.getFullName());
                        } else {
                            LOGGER.log(
                                    Level.INFO,
                                    "{0} has already started, skipping notification of queued",
                                    job.getFullName());
                        }
                    } catch (GitLabApiException e) {
                        if (!isCannotTransitionStatus(e)) {
                            LOGGER.log(Level.WARNING, String.format("Exception caught: %s", e.getMessage()));
                        }
                    }
                } catch (IOException | InterruptedException e) {
                    LOGGER.log(
                            Level.INFO,
                            "Could not send commit status notification for " + job.getFullName() + " to "
                                    + source.getServerName(),
                            e);
                } finally {
                    clearPendingNonce(job, nonce);
                }
            });
        }

        private boolean isPendingNonceCurrent(Job<?, ?> job, Long nonce) {
            synchronized (resolving) {
                return nonce.equals(resolving.get(job));
            }
        }

        private void clearPendingNonce(Job<?, ?> job, Long nonce) {
            synchronized (resolving) {
                if (nonce.equals(resolving.get(job))) {
                    resolving.remove(job);
                }
            }
        }
    }

    @Extension
    public static class JobCheckOutListener extends SCMListener {

        @Override
        public void onCheckout(
                Run<?, ?> build,
                SCM scm,
                FilePath workspace,
                TaskListener listener,
                File changelogFile,
                SCMRevisionState pollingBaseline) {
            LOGGER.log(Level.FINE, String.format("SCMListener: Checkout > %s", build.getFullDisplayName()));
            sendNotifications(build, listener, false);
        }
    }

    /**
     * Sends notifications to GitLab on Run completed.
     */
    @Extension
    public static class JobCompletedListener extends RunListener<Run<?, ?>> {

        @Override
        public void onCompleted(Run<?, ?> build, @NonNull TaskListener listener) {
            LOGGER.log(Level.FINE, String.format("RunListener: Complete > %s", build.getFullDisplayName()));
            sendNotifications(build, listener, true);
            logComment(build, listener);
        }

        @Override
        public void onStarted(Run<?, ?> run, TaskListener listener) {
            LOGGER.log(Level.FINE, String.format("RunListener: Started > %s", run.getFullDisplayName()));
            sendNotifications(run, listener, false);
        }
    }
}
