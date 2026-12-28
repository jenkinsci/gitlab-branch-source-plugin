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
import java.util.LinkedHashSet;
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
     * Tracks per-key synchronization and active nonterminal ({@code PENDING}/{@code RUNNING}) commit
     * status destinations keyed by {@code (serverUrl, projectPath, mrIid, hash, statusName)} so that:
     * <ul>
     *   <li>Notifications for the same status stream are serialized across routing, submission, and
     *       reconciliation.
     *   <li>Entries remain pinned while any caller holds or waits on the state's monitor or while
     *       unresolved nonterminal targets exist, and are removed as soon as they become inactive.
     *   <li>Mirrored projects on different GitLab servers do not collide.
     * </ul>
     */
    private static final Map<MergeRequestStatusKey, MergeRequestStatusState> MR_STATUS_STATES = new HashMap<>();

    static void clearTrackedMergeRequestStatuses() {
        synchronized (MR_STATUS_STATES) {
            MR_STATUS_STATES.clear();
        }
    }

    static int trackedMergeRequestStatusCount() {
        synchronized (MR_STATUS_STATES) {
            return MR_STATUS_STATES.size();
        }
    }

    private static MergeRequestStatusState acquireStatusState(MergeRequestStatusKey key) {
        synchronized (MR_STATUS_STATES) {
            MergeRequestStatusState state = MR_STATUS_STATES.computeIfAbsent(key, k -> new MergeRequestStatusState());
            state.inUseCount++;
            return state;
        }
    }

    private static void releaseStatusStateLocked(MergeRequestStatusKey key, MergeRequestStatusState state) {
        synchronized (MR_STATUS_STATES) {
            state.inUseCount--;
            if (state.inUseCount == 0 && !state.running && state.activeTargets.isEmpty()) {
                MR_STATUS_STATES.remove(key, state);
            }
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

    static boolean sendCommitStatus(
            GitLabApi gitLabApi,
            String projectPath,
            String hash,
            Constants.CommitBuildState state,
            CommitStatus status,
            SCMRevision revision,
            BooleanSupplier shouldSend)
            throws GitLabApiException {
        return sendCommitStatus(gitLabApi, projectPath, hash, state, status, revision, shouldSend, null);
    }

    static boolean sendCommitStatus(
            GitLabApi gitLabApi,
            String projectPath,
            String hash,
            Constants.CommitBuildState state,
            CommitStatus status,
            SCMRevision revision,
            BooleanSupplier shouldSend,
            String ownerJobUrl)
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
                shouldSend,
                ownerJobUrl);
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
     * {@code (serverUrl, projectPath, mrIid, hash, statusName)} so delayed queued notifications
     * cannot overtake or cancel newer {@code RUNNING}/terminal updates. If a previous nonterminal
     * status ({@code PENDING}/{@code RUNNING}) was posted to a different pipeline, the superseded
     * destination is canceled on nonterminal switches and given the terminal state on completion so
     * it is not left pending or running indefinitely.
     */
    private static boolean sendMergeRequestCommitStatus(
            GitLabApi gitLabApi,
            String projectPath,
            String hash,
            Constants.CommitBuildState state,
            CommitStatus status,
            MergeRequestSCMRevision revision,
            BooleanSupplier shouldSend,
            String ownerJobUrl)
            throws GitLabApiException {
        MergeRequestSCMHead mrHead = (MergeRequestSCMHead) revision.getHead();
        String sourceBranch = getRevisionRef(revision);
        Long mrIid = parseMergeRequestIid(mrHead);
        MergeRequestStatusKey key =
                new MergeRequestStatusKey(normalizeServerUrl(gitLabApi), projectPath, mrIid, hash, status.getName());
        MergeRequestStatusState statusState = acquireStatusState(key);

        synchronized (statusState) {
            try {
                if (shouldSend != null && !shouldSend.getAsBoolean()) {
                    return false;
                }
                if (state == Constants.CommitBuildState.PENDING && statusState.running) {
                    LOGGER.log(
                            Level.FINE,
                            "Skipping obsolete PENDING status for {0}!{1} ({2}) because build is already running",
                            new Object[] {projectPath, mrIid, hash});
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

                CommitStatus created = gitLabApi.getCommitsApi().addCommitStatus(targetProject, hash, state, status);
                Long postedPipelineId = (created != null && created.getPipelineId() != null)
                        ? created.getPipelineId()
                        : status.getPipelineId();
                PostedStatusTarget currentTarget =
                        new PostedStatusTarget(targetProject, status.getRef(), postedPipelineId);
                reconcileTrackedMergeRequestStatusLocked(
                        gitLabApi,
                        statusState,
                        projectPath,
                        mrHead,
                        mergeRequest,
                        matchingPipelines,
                        hash,
                        state,
                        status,
                        ownerJobUrl,
                        currentTarget);
                return true;
            } finally {
                releaseStatusStateLocked(key, statusState);
            }
        }
    }

    static void cancelTrackedPendingStatus(
            GitLabApi gitLabApi,
            MergeRequestStatusKey key,
            String hash,
            String statusName,
            String targetUrl,
            String description) {
        MergeRequestStatusState statusState = acquireStatusState(key);
        synchronized (statusState) {
            try {
                if (statusState.running || statusState.activeTargets.isEmpty()) {
                    return;
                }
                List<PostedStatusTarget> pendingTargets = new ArrayList<>(statusState.activeTargets);
                statusState.activeTargets.clear();
                CommitStatus template = new CommitStatus();
                template.setName(statusName);
                template.setTargetUrl(targetUrl);
                template.setDescription(description);
                for (PostedStatusTarget target : pendingTargets) {
                    CommitStatus cancelStatus =
                            copyStatusForTarget(template, target, Constants.CommitBuildState.CANCELED);
                    try {
                        gitLabApi
                                .getCommitsApi()
                                .addCommitStatus(
                                        target.projectIdOrPath,
                                        hash,
                                        Constants.CommitBuildState.CANCELED,
                                        cancelStatus);
                    } catch (GitLabApiException e) {
                        LOGGER.log(
                                Level.FINE,
                                String.format(
                                        "Could not cancel queued MR commit status on project %s ref %s pipeline %s: %s",
                                        target.projectIdOrPath, target.ref, target.pipelineId, e.getMessage()),
                                e);
                    }
                }
            } finally {
                releaseStatusStateLocked(key, statusState);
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

    private static boolean isNonTerminalState(Constants.CommitBuildState state) {
        return state == Constants.CommitBuildState.PENDING || state == Constants.CommitBuildState.RUNNING;
    }

    private static void reconcileTrackedMergeRequestStatusLocked(
            GitLabApi gitLabApi,
            MergeRequestStatusState statusState,
            String projectPath,
            MergeRequestSCMHead mrHead,
            MergeRequest mergeRequest,
            List<Pipeline> matchingPipelines,
            String hash,
            Constants.CommitBuildState state,
            CommitStatus status,
            String ownerJobUrl,
            PostedStatusTarget currentTarget) {
        List<PostedStatusTarget> supersededTargets = new ArrayList<>();
        boolean nonTerminal = isNonTerminalState(state);

        if (nonTerminal) {
            for (PostedStatusTarget prev : statusState.activeTargets) {
                if (!prev.sameDestination(currentTarget)) {
                    supersededTargets.add(prev);
                }
            }
            statusState.activeTargets.add(currentTarget);
            if (state == Constants.CommitBuildState.RUNNING) {
                statusState.running = true;
            }
        } else {
            for (PostedStatusTarget prev : statusState.activeTargets) {
                if (!prev.sameDestination(currentTarget)) {
                    supersededTargets.add(prev);
                }
            }
            statusState.activeTargets.clear();
            statusState.running = false;
        }

        // Recover any open nonterminal status owned by this build/job on other matching MR pipelines
        // (e.g. after a Jenkins restart)
        recoverOpenTargetsFromGitLab(
                gitLabApi,
                projectPath,
                mrHead,
                mergeRequest,
                matchingPipelines,
                hash,
                status.getName(),
                status.getTargetUrl(),
                ownerJobUrl,
                currentTarget,
                supersededTargets);

        if (supersededTargets.isEmpty()) {
            return;
        }

        Constants.CommitBuildState reconcileState = nonTerminal ? Constants.CommitBuildState.CANCELED : state;
        for (PostedStatusTarget prev : supersededTargets) {
            CommitStatus reconcileStatus = copyStatusForTarget(status, prev, reconcileState);
            boolean resolved = false;
            try {
                gitLabApi.getCommitsApi().addCommitStatus(prev.projectIdOrPath, hash, reconcileState, reconcileStatus);
                resolved = true;
            } catch (GitLabApiException e) {
                String msg = e.getMessage();
                if (e.getHttpStatus() == 404 || (msg != null && msg.contains("Cannot transition status"))) {
                    resolved = true;
                }
                LOGGER.log(
                        Level.FINE,
                        String.format(
                                "Could not update superseded MR commit status on project %s ref %s pipeline %s: %s",
                                prev.projectIdOrPath, prev.ref, prev.pipelineId, msg),
                        e);
            }
            if (nonTerminal && resolved) {
                statusState.activeTargets.remove(prev);
            }
        }
    }

    private static void recoverOpenTargetsFromGitLab(
            GitLabApi gitLabApi,
            String projectPath,
            MergeRequestSCMHead mrHead,
            MergeRequest mergeRequest,
            List<Pipeline> matchingPipelines,
            String hash,
            String statusName,
            String currentTargetUrl,
            String ownerJobUrl,
            PostedStatusTarget currentTarget,
            List<PostedStatusTarget> supersededTargets) {
        if (matchingPipelines.size() <= 1 || statusName == null || statusName.isEmpty()) {
            return;
        }
        boolean hasOwnerIdentity = (currentTargetUrl != null && !currentTargetUrl.isEmpty())
                || (ownerJobUrl != null && !ownerJobUrl.isEmpty());
        if (!hasOwnerIdentity) {
            return;
        }
        for (Pipeline candidate : matchingPipelines) {
            if (candidate.getId() == null || candidate.getRef() == null) {
                continue;
            }
            if (!isPotentiallyNonTerminalPipeline(candidate)) {
                continue;
            }
            Object candidateProject = candidate.getProjectId();
            if (candidateProject == null) {
                candidateProject = isMergeRequestRef(candidate.getRef())
                        ? projectPath
                        : resolveFallbackProject(mergeRequest, mrHead, projectPath);
            }
            PostedStatusTarget candidateTarget =
                    new PostedStatusTarget(candidateProject, candidate.getRef(), candidate.getId());
            if (candidateTarget.sameDestination(currentTarget)
                    || containsDestination(supersededTargets, candidateTarget)) {
                continue;
            }
            if (hasOpenOwnedCommitStatus(
                    gitLabApi, candidateProject, hash, candidate, statusName, currentTargetUrl, ownerJobUrl)) {
                supersededTargets.add(candidateTarget);
            }
        }
    }

    private static boolean containsDestination(List<PostedStatusTarget> targets, PostedStatusTarget candidate) {
        for (PostedStatusTarget existing : targets) {
            if (existing.sameDestination(candidate)) {
                return true;
            }
        }
        return false;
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

    private static boolean hasOpenOwnedCommitStatus(
            GitLabApi gitLabApi,
            Object projectIdOrPath,
            String hash,
            Pipeline pipeline,
            String statusName,
            String currentTargetUrl,
            String ownerJobUrl) {
        try {
            CommitStatusFilter filter = new CommitStatusFilter()
                    .withRef(pipeline.getRef())
                    .withName(statusName)
                    .withAll(true);
            List<CommitStatus> statuses = gitLabApi.getCommitsApi().getCommitStatuses(projectIdOrPath, hash, filter);
            if (statuses == null || statuses.isEmpty()) {
                return false;
            }
            CommitStatus latest = null;
            for (CommitStatus cs : statuses) {
                if (cs == null || !statusName.equals(cs.getName())) {
                    continue;
                }
                if (cs.getPipelineId() != null && !pipeline.getId().equals(cs.getPipelineId())) {
                    continue;
                }
                if (latest == null
                        || (cs.getId() != null && (latest.getId() == null || cs.getId() > latest.getId()))
                        || (cs.getId() == null && latest.getId() == null)) {
                    latest = cs;
                }
            }
            if (latest == null
                    || latest.getStatus() == null
                    || !isOwnedByCurrentBuildOrJob(latest, currentTargetUrl, ownerJobUrl)) {
                return false;
            }
            return "pending".equalsIgnoreCase(latest.getStatus()) || "running".equalsIgnoreCase(latest.getStatus());
        } catch (GitLabApiException e) {
            LOGGER.log(
                    Level.FINE,
                    String.format(
                            "Could not inspect commit statuses on project %s pipeline %s for recovery: %s",
                            projectIdOrPath, pipeline.getId(), e.getMessage()),
                    e);
            return false;
        } catch (RuntimeException e) {
            if (e.getCause() instanceof GitLabApiException || e.getCause() instanceof IOException) {
                LOGGER.log(
                        Level.FINE,
                        String.format(
                                "Could not fetch next page of commit statuses on project %s pipeline %s for recovery: %s",
                                projectIdOrPath, pipeline.getId(), e.getCause().getMessage()),
                        e);
                return false;
            }
            throw e;
        }
    }

    private static CommitStatus copyStatusForTarget(
            CommitStatus original, PostedStatusTarget target, Constants.CommitBuildState state) {
        CommitStatus copy = new CommitStatus();
        copy.setName(original.getName());
        copy.setTargetUrl(original.getTargetUrl());
        copy.setDescription(original.getDescription());
        copy.setCoverage(original.getCoverage());
        copy.setAllowFailure(original.isAllowFailure());
        copy.setStatus(state.name());
        copy.setRef(target.ref);
        copy.setPipelineId(target.pipelineId);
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

    private static final class MergeRequestStatusState {
        private final Set<PostedStatusTarget> activeTargets = new LinkedHashSet<>();
        private boolean running;
        private int inUseCount;
    }

    static final class MergeRequestStatusKey {
        private final String serverUrl;
        private final String projectPath;
        private final Long mrIid;
        private final String hash;
        private final String statusName;

        MergeRequestStatusKey(String serverUrl, String projectPath, Long mrIid, String hash, String statusName) {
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
            if (!(o instanceof MergeRequestStatusKey)) {
                return false;
            }
            MergeRequestStatusKey that = (MergeRequestStatusKey) o;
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

    private static final class PostedStatusTarget {
        private final Object projectIdOrPath;
        private final String ref;
        private final Long pipelineId;

        private PostedStatusTarget(Object projectIdOrPath, String ref, Long pipelineId) {
            this.projectIdOrPath = projectIdOrPath;
            this.ref = ref;
            this.pipelineId = pipelineId;
        }

        private boolean sameDestination(PostedStatusTarget other) {
            if (this.pipelineId != null && other.pipelineId != null) {
                return this.pipelineId.equals(other.pipelineId);
            }
            return Objects.equals(this.projectIdOrPath, other.projectIdOrPath) && Objects.equals(this.ref, other.ref);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof PostedStatusTarget)) {
                return false;
            }
            PostedStatusTarget that = (PostedStatusTarget) o;
            return Objects.equals(projectIdOrPath, that.projectIdOrPath)
                    && Objects.equals(ref, that.ref)
                    && Objects.equals(pipelineId, that.pipelineId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(projectIdOrPath, ref, pipelineId);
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
                    jsl.pendingMrStatuses.remove(build.getParent());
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
                        null,
                        getJobUrl(build.getParent()));

                listener.getLogger().format("[GitLab Pipeline Status] Notified%n");
            } catch (GitLabApiException e) {
                if (!e.getMessage().contains(("Cannot transition status"))) {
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
        private final Map<Job, PendingMrStatus> pendingMrStatuses = new HashMap<>();

        private static final class PendingMrStatus {
            private final MergeRequestStatusKey key;
            private final String hash;
            private final String statusName;
            private final String targetUrl;
            private final String serverName;
            private final String credentialsId;
            private final String jobFullName;

            private PendingMrStatus(
                    MergeRequestStatusKey key,
                    String hash,
                    String statusName,
                    String targetUrl,
                    String serverName,
                    String credentialsId,
                    String jobFullName) {
                this.key = key;
                this.hash = hash;
                this.statusName = statusName;
                this.targetUrl = targetUrl;
                this.serverName = serverName;
                this.credentialsId = credentialsId;
                this.jobFullName = jobFullName;
            }
        }

        /**
         * Cleans up queued MR pending commit statuses and releases in-memory tracking when a queued
         * item is canceled before a build starts.
         */
        @Override
        public void onLeft(final Queue.LeftItem li) {
            if (!li.isCancelled() || !(li.task instanceof Job)) {
                return;
            }
            final Job<?, ?> job = (Job) li.task;
            final PendingMrStatus pending;
            synchronized (resolving) {
                resolving.remove(job);
                pending = pendingMrStatuses.remove(job);
            }
            if (pending == null) {
                return;
            }
            Computer.threadPoolForRemoting.submit(() -> {
                try (ACLContext ctx = ACL.as(Tasks.getAuthenticationOf(li.task))) {
                    GitLabApi gitLabApi = GitLabHelper.apiBuilder(job, pending.serverName, pending.credentialsId);
                    cancelTrackedPendingStatus(
                            gitLabApi,
                            pending.key,
                            pending.hash,
                            pending.statusName,
                            pending.targetUrl,
                            pending.jobFullName + ": Build canceled while queued.");
                }
            });
        }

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
                        PendingMrStatus pendingRecord = null;
                        if (revision instanceof MergeRequestSCMRevision) {
                            MergeRequestSCMHead mrHead = (MergeRequestSCMHead) revision.getHead();
                            Long mrIid = parseMergeRequestIid(mrHead);
                            MergeRequestStatusKey mrKey = new MergeRequestStatusKey(
                                    normalizeServerUrl(gitLabApi),
                                    source.getProjectPath(),
                                    mrIid,
                                    hash,
                                    status.getName());
                            pendingRecord = new PendingMrStatus(
                                    mrKey,
                                    hash,
                                    status.getName(),
                                    url,
                                    source.getServerName(),
                                    source.getCredentialsId(),
                                    job.getFullName());
                        }
                        final PendingMrStatus recordToTrack = pendingRecord;

                        boolean notified = sendCommitStatus(
                                gitLabApi,
                                source.getProjectPath(),
                                hash,
                                state,
                                status,
                                revision,
                                () -> consumePendingNonce(job, nonce, recordToTrack),
                                url);

                        if (notified) {
                            LOGGER.log(Level.INFO, "{0} Notified", job.getFullName());
                        }
                    } catch (GitLabApiException e) {
                        if (!e.getMessage().contains("Cannot transition status")) {
                            LOGGER.log(Level.WARNING, String.format("Exception caught: %s", e.getMessage()));
                        }
                    }
                } catch (IOException | InterruptedException e) {
                    LOGGER.log(
                            Level.INFO,
                            "Could not send commit status notification for " + job.getFullName() + " to "
                                    + source.getServerName(),
                            e);
                }
            });
        }

        private boolean consumePendingNonce(Job<?, ?> job, Long nonce, PendingMrStatus pendingRecord) {
            synchronized (resolving) {
                if (!nonce.equals(resolving.get(job))) {
                    // it's not our nonce, so drop
                    LOGGER.log(
                            Level.INFO, "{0} has already started, skipping notification of queued", job.getFullName());
                    return false;
                }
                // it is our nonce, so remove it
                resolving.remove(job);
                if (pendingRecord != null) {
                    pendingMrStatuses.put(job, pendingRecord);
                }
                return true;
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
