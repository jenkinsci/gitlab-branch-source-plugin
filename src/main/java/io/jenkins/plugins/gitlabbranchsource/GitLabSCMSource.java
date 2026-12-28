package io.jenkins.plugins.gitlabbranchsource;

import static com.cloudbees.plugins.credentials.CredentialsProvider.lookupCredentials;
import static com.cloudbees.plugins.credentials.domains.URIRequirementBuilder.fromUri;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper.apiBuilder;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper.branchUriTemplate;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper.commitUriTemplate;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper.getServerUrlFromName;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper.mergeRequestUriTemplate;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper.splitPath;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper.tagUriTemplate;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabIcons.ICON_GITLAB;

import com.cloudbees.plugins.credentials.CredentialsMatcher;
import com.cloudbees.plugins.credentials.CredentialsMatchers;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardCredentials;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.cloudbees.plugins.credentials.common.StandardUsernameCredentials;
import com.cloudbees.plugins.credentials.domains.DomainRequirement;
import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import hudson.Extension;
import hudson.ExtensionList;
import hudson.Util;
import hudson.console.HyperlinkNote;
import hudson.model.Action;
import hudson.model.Item;
import hudson.model.ItemGroup;
import hudson.model.Queue;
import hudson.model.TaskListener;
import hudson.scm.SCM;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.gitlabbranchsource.helpers.GitLabAvatar;
import io.jenkins.plugins.gitlabbranchsource.helpers.GitLabLink;
import io.jenkins.plugins.gitlabbranchsource.helpers.Sleeper;
import io.jenkins.plugins.gitlabserverconfig.credentials.GroupAccessToken;
import io.jenkins.plugins.gitlabserverconfig.credentials.PersonalAccessToken;
import io.jenkins.plugins.gitlabserverconfig.servers.GitLabServer;
import io.jenkins.plugins.gitlabserverconfig.servers.GitLabServers;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import jenkins.model.Jenkins;
import jenkins.plugins.git.AbstractGitSCMSource;
import jenkins.plugins.git.GitTagSCMRevision;
import jenkins.plugins.git.traits.GitBrowserSCMSourceTrait;
import jenkins.scm.api.SCMFile;
import jenkins.scm.api.SCMFileSystem;
import jenkins.scm.api.SCMHead;
import jenkins.scm.api.SCMHeadCategory;
import jenkins.scm.api.SCMHeadEvent;
import jenkins.scm.api.SCMHeadObserver;
import jenkins.scm.api.SCMHeadOrigin;
import jenkins.scm.api.SCMProbe;
import jenkins.scm.api.SCMProbeStat;
import jenkins.scm.api.SCMRevision;
import jenkins.scm.api.SCMSourceCriteria;
import jenkins.scm.api.SCMSourceDescriptor;
import jenkins.scm.api.SCMSourceEvent;
import jenkins.scm.api.SCMSourceOwner;
import jenkins.scm.api.metadata.ContributorMetadataAction;
import jenkins.scm.api.metadata.ObjectMetadataAction;
import jenkins.scm.api.metadata.PrimaryInstanceMetadataAction;
import jenkins.scm.api.mixin.ChangeRequestCheckoutStrategy;
import jenkins.scm.api.trait.SCMNavigatorTraitDescriptor;
import jenkins.scm.api.trait.SCMSourceRequest;
import jenkins.scm.api.trait.SCMSourceTrait;
import jenkins.scm.api.trait.SCMTraitDescriptor;
import jenkins.scm.impl.ChangeRequestSCMHeadCategory;
import jenkins.scm.impl.TagSCMHeadCategory;
import jenkins.scm.impl.UncategorizedSCMHeadCategory;
import jenkins.scm.impl.form.NamedArrayList;
import jenkins.scm.impl.trait.Discovery;
import jenkins.scm.impl.trait.Selection;
import org.apache.commons.lang3.StringUtils;
import org.gitlab4j.api.GitLabApi;
import org.gitlab4j.api.GitLabApiException;
import org.gitlab4j.api.models.AccessLevel;
import org.gitlab4j.api.models.Branch;
import org.gitlab4j.api.models.Member;
import org.gitlab4j.api.models.MergeRequest;
import org.gitlab4j.api.models.Project;
import org.gitlab4j.api.models.ProjectFilter;
import org.gitlab4j.api.models.Tag;
import org.gitlab4j.models.Constants;
import org.gitlab4j.models.Constants.MergeRequestState;
import org.jenkins.ui.icon.IconSpec;
import org.jenkinsci.Symbol;
import org.jenkinsci.plugins.gitclient.GitClient;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;
import org.springframework.security.core.Authentication;

public class GitLabSCMSource extends AbstractGitSCMSource {

    public static final Logger LOGGER = Logger.getLogger(GitLabSCMSource.class.getName());
    private final String serverName;
    private final String projectOwner;
    private final String projectPath;
    private String projectName;
    private String credentialsId;
    private List<SCMSourceTrait> traits = new ArrayList<>();
    private String sshRemote;
    private String httpRemote;
    private transient Project gitlabProject;
    private Long projectId;
    private Long lastRetrieveTimestamp;
    private Integer indexingTimeout = 0;

    private static final Integer MAX_RETRIES = 5;

    private static final Integer INITIAL_DELAY_MS = 5000;

    /**
     * The cache of {@link ObjectMetadataAction} instances for each open MR.
     */
    @NonNull
    private transient /* effectively final */ Map<Long, ObjectMetadataAction> mergeRequestMetadataCache =
            new ConcurrentHashMap<>();
    /**
     * The cache of {@link ObjectMetadataAction} instances for each open MR.
     */
    @NonNull
    private transient /* effectively final */ Map<Long, ContributorMetadataAction> mergeRequestContributorCache =
            new ConcurrentHashMap<>();

    @DataBoundConstructor
    public GitLabSCMSource(String serverName, String projectOwner, String projectPath) {
        this.serverName = serverName;
        this.projectOwner = projectOwner;
        this.projectPath = projectPath;
    }

    public String getServerName() {
        return serverName;
    }

    public String getProjectOwner() {
        return projectOwner;
    }

    public String getProjectPath() {
        return projectPath;
    }

    public String getHttpRemote() {
        return httpRemote;
    }

    public void setHttpRemote(String httpRemote) {
        this.httpRemote = httpRemote;
    }

    public String getSshRemote() {
        return sshRemote;
    }

    public void setSshRemote(String sshRemote) {
        this.sshRemote = sshRemote;
    }

    public Long getLastRetrieveTimestamp() {
        return lastRetrieveTimestamp;
    }

    public void setLastRetrieveTimestamp(Long lastRetrieveTimestamp) {
        this.lastRetrieveTimestamp = lastRetrieveTimestamp;
    }

    public String getProjectName() {
        return projectName;
    }

    /**
     * Only used for saving project name for {@link GitLabSCMNavigator}
     *
     * @param projectName the name of the project
     */
    public void setProjectName(String projectName) {
        this.projectName = projectName;
    }

    @Override
    public String getCredentialsId() {
        return credentialsId;
    }

    @DataBoundSetter
    public void setCredentialsId(String credentialsId) {
        this.credentialsId = credentialsId;
    }

    public Integer getIndexingTimeout() {
        return indexingTimeout;
    }

    @DataBoundSetter
    public void setIndexingTimeout(Integer indexingTimeout) {
        this.indexingTimeout = indexingTimeout;
    }

    @Override
    public String getRemote() {
        return GitLabSCMBuilder.checkoutUriTemplate(
                        getOwner(),
                        getServerUrlFromName(serverName),
                        getHttpRemote(),
                        getSshRemote(),
                        getCredentialsId(),
                        projectPath)
                .expand();
    }

    /**
     * See {@link #getGitlabProject(GitLabApi)}.<br/>
     * This method uses this object's pre-configured {@link #getOwner()} and {@link #serverName}
     * to build the GitLab API endpoint that will be used.
     *
     * @see #getGitlabProject(GitLabApi)
     */
    protected Project getGitlabProject() throws GitLabApiException {
        if (gitlabProject == null) {
            try (GitLabApi gitLabApi = createGitLabApi()) {
                getGitlabProject(gitLabApi);
            }
        }
        return gitlabProject;
    }

    private GitLabApi createGitLabApi() {
        GitLabApi gitLabApi = apiBuilder(this.getOwner(), serverName, credentialsId);
        if (indexingTimeout != null && indexingTimeout > 0) {
            int timeoutMillis =
                    (int) Math.min(TimeUnit.SECONDS.toMillis(indexingTimeout.longValue()), Integer.MAX_VALUE);
            gitLabApi.setRequestTimeout(timeoutMillis, timeoutMillis);
        }
        return gitLabApi;
    }

    private GitLabApi registerApi(
            GitLabApi gitLabApi,
            AtomicReference<GitLabApi> activeApi,
            AtomicBoolean cancelled,
            AtomicBoolean apiClosed) {
        activeApi.set(gitLabApi);
        if (cancelled.get()) {
            closeApi(activeApi, apiClosed);
        }
        return gitLabApi;
    }

    private static void cancelApiTask(
            @Nullable Future<?> future,
            AtomicReference<GitLabApi> activeApi,
            AtomicBoolean cancelled,
            AtomicBoolean apiClosed) {
        // Close admission before interrupting. The caller's publication lock drains work already in progress.
        cancelled.set(true);
        if (future != null) {
            future.cancel(true);
        }
        closeApi(activeApi, apiClosed);
    }

    private static void closeApi(AtomicReference<GitLabApi> activeApi, AtomicBoolean apiClosed) {
        GitLabApi gitLabApi = activeApi.get();
        if (gitLabApi != null && apiClosed.compareAndSet(false, true)) {
            gitLabApi.close();
        }
    }

    /**
     * Returns the configuration of the corresponding GitLab project. As a side-effect, fills in
     * the {@link #sshRemote}, {@link #httpRemote} and {@link #projectId} fields.<br/>
     * Note that if any error occurs when communicating with the GitLab API,
     * the fields mentioned above may be left empty. Only if this method returns successfully
     * can they be guaranteed to be filled in.
     *
     * @param gitLabApi The reference to the GitLab API server.
     * @return The GitLab Project representing this object, as pointed at by the {@link #projectPath}.
     * @throws GitLabApiException When any exception occurs while communicating with a GitLab API endpoint.
     */
    protected Project getGitlabProject(GitLabApi gitLabApi) throws GitLabApiException {
        return getGitlabProject(gitLabApi, new Object(), new AtomicBoolean());
    }

    private Project getGitlabProject(GitLabApi gitLabApi, Object retrievalLock, AtomicBoolean cancelled)
            throws GitLabApiException {
        if (gitlabProject == null) {
            ExecutorService executor = Executors.newSingleThreadExecutor();
            Authentication auth = Jenkins.getAuthentication2();

            Future<Project> future = executor.submit(() -> {
                try (ACLContext aclCtx = ACL.as2(auth)) {
                    return gitLabApi.getProjectApi().getProject(projectPath);
                }
            });

            Project project;
            try {
                if (indexingTimeout != null && indexingTimeout > 0) {
                    project = future.get(indexingTimeout, TimeUnit.SECONDS);
                } else {
                    project = future.get();
                }
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof GitLabApiException) {
                    throw (GitLabApiException) cause;
                }
                throw new RuntimeException(e);
            } catch (InterruptedException e) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            } catch (TimeoutException e) {
                future.cancel(true);
                throw new RuntimeException("Operation timed out while fetching data from GitLab", e);
            } finally {
                executor.shutdown();
            }
            String projectSshRemote = project.getSshUrlToRepo();
            String projectHttpRemote = project.getHttpUrlToRepo();
            Long id = project.getId();
            // Publish the complete snapshot before owner saving, or discard it after cancellation.
            synchronized (retrievalLock) {
                if (cancelled.get()) {
                    throw new CancellationException("Retrieval cancelled before publishing project metadata");
                }
                sshRemote = projectSshRemote;
                httpRemote = projectHttpRemote;
                projectId = id;
                gitlabProject = project;
            }
        }
        return gitlabProject;
    }

    // This method always returns the latest list of members of the project
    public HashMap<String, AccessLevel> getMembers() {
        GitLabApi gitLabApi = createGitLabApi();
        try {
            return getMembers(gitLabApi);
        } finally {
            gitLabApi.close();
        }
    }

    private HashMap<String, AccessLevel> getMembers(GitLabApi gitLabApi) {
        HashMap<String, AccessLevel> members = new HashMap<>();
        try {
            for (Member m : getMembersWithRetries(gitLabApi)) {
                members.put(m.getUsername(), m.getAccessLevel());
            }
        } catch (GitLabApiException e) {
            LOGGER.log(Level.WARNING, "Exception while fetching members" + e, e);
            return new HashMap<>();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
        return members;
    }

    private List<Member> getMembersWithRetries(GitLabApi gitLabApi) throws GitLabApiException, InterruptedException {
        int delay = INITIAL_DELAY_MS;
        int attemptNb = 0;
        final Sleeper sleeper = new Sleeper();
        while (true) {
            try {
                return gitLabApi.getProjectApi().getAllMembers(projectPath);
            } catch (GitLabApiException | RuntimeException e) {
                if (isRateLimitException(e)) {
                    sleeper.sleep(delay);
                    delay *= 2;
                    attemptNb++;
                    if (attemptNb > MAX_RETRIES) {
                        throw e;
                    }
                    continue;
                }
                throw e;
            }
        }
    }

    private static boolean isRateLimitException(Exception e) {
        if (e instanceof GitLabApiException) {
            return ((GitLabApiException) e).getHttpStatus() == 429;
        } else if (e.getCause() != null && e.getCause().getClass().isAssignableFrom(GitLabApiException.class)) {
            GitLabApiException cause = (GitLabApiException) e.getCause();
            return cause.getHttpStatus() == 429;
        }
        return false;
    }

    public Long getProjectId() {
        return projectId;
    }

    @DataBoundSetter
    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    @NonNull
    @Override
    public List<SCMSourceTrait> getTraits() {
        return Collections.unmodifiableList(traits);
    }

    @DataBoundSetter
    public void setTraits(List<SCMSourceTrait> traits) {
        this.traits = new ArrayList<>(Util.fixNull(traits));
    }

    /**
     * Saves the current state of this object into a configuration file.
     *
     * @throws IOException When saving into the file fails.
     */
    private void saveOwner() throws IOException {
        SCMSourceOwner owner = this.getOwner();
        if (owner != null) {
            // Cancellation cleanup may restore interruption before this file-backed save.
            boolean interrupted = Thread.interrupted();
            try {
                owner.save();
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /**
     * When the jobDSL plugin is called, one of the retrieve() methods ends up being called.
     * When those methods fail to communicate with GitLab, the config.xml file corresponding to
     * the pipeline being analysed is not saved.
     * Later, the jobDSL only calls those methods to update the configurations when there are
     * changes to the configuration.
     * <p/>
     * Because in the above case, the config didn't change, these retrieve() methods are never
     * called again.
     * Save a timestamp after a GitLab API or client initialization failure so Job DSL can retry
     * an otherwise unchanged configuration. Successful retrievals must not update this field: Branch API includes it
     * in the source configuration digest, so changing it would cause organisation scans to
     * reindex unchanged projects.
     *
     * @throws IOException When saving into the file fails.
     */
    private void saveTimestampInOwner() throws IOException {
        setLastRetrieveTimestamp(System.currentTimeMillis());
        saveOwner();
    }

    @Override
    protected SCMRevision retrieve(@NonNull SCMHead head, @NonNull TaskListener listener)
            throws IOException, InterruptedException {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<SCMRevision> future = null;
        AtomicReference<GitLabApi> activeApi = new AtomicReference<>();
        AtomicBoolean cancelled = new AtomicBoolean();
        AtomicBoolean apiClosed = new AtomicBoolean();
        Object retrievalLock = new Object();
        Authentication auth = Jenkins.getAuthentication2();
        try {
            future = executor.submit(() -> {
                try (ACLContext aclCtx = ACL.as2(auth)) {
                    GitLabApi gitLabApi = registerApi(createGitLabApi(), activeApi, cancelled, apiClosed);
                    if (cancelled.get()) {
                        return null;
                    }
                    return retrieveRevision(gitLabApi, head, listener, retrievalLock, cancelled);
                }
            });

            if (indexingTimeout != null && indexingTimeout > 0) {
                return future.get(indexingTimeout, TimeUnit.SECONDS);
            } else {
                return future.get();
            }
        } catch (TimeoutException e) {
            listener.getLogger().println("SCM revision fetch operation timed out");
            cancelApiTask(future, activeApi, cancelled, apiClosed);
            synchronized (retrievalLock) {
                saveTimestampInOwner();
            }
            throw new IOException("SCM revision fetch operation timed out", e);
        } catch (InterruptedException e) {
            listener.getLogger().println("Failed to retrieve SCM revision");
            cancelApiTask(future, activeApi, cancelled, apiClosed);
            synchronized (retrievalLock) {
                saveTimestampInOwner();
            }
            throw e;
        } catch (ExecutionException e) {
            synchronized (retrievalLock) {
                saveTimestampInOwner();
            }
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            String message = "Failed to retrieve SCM revision for " + head.getName();
            listener.getLogger().println(message);
            throw new IOException(message, cause != null ? cause : e);
        } finally {
            executor.shutdown();
            closeApi(activeApi, apiClosed);
        }
    }

    private SCMRevision retrieveRevision(
            GitLabApi gitLabApi, SCMHead head, TaskListener listener, Object retrievalLock, AtomicBoolean cancelled)
            throws GitLabApiException {
        getGitlabProject(gitLabApi, retrievalLock, cancelled);
        if (head instanceof BranchSCMHead) {
            listener.getLogger().format("Querying the current revision of branch %s...%n", head.getName());
            String revision = gitLabApi
                    .getRepositoryApi()
                    .getBranch(gitlabProject, head.getName())
                    .getCommit()
                    .getId();
            listener.getLogger().format("Current revision of branch %s is %s%n", head.getName(), revision);
            return new BranchSCMRevision((BranchSCMHead) head, revision);
        } else if (head instanceof MergeRequestSCMHead) {
            MergeRequestSCMHead h = (MergeRequestSCMHead) head;
            listener.getLogger().format("Querying the current revision of merge request #%s...%n", h.getId());
            MergeRequest mr = gitLabApi.getMergeRequestApi().getMergeRequest(gitlabProject, Long.parseLong(h.getId()));
            String targetSha = gitLabApi
                    .getRepositoryApi()
                    .getBranch(mr.getTargetProjectId(), mr.getTargetBranch())
                    .getCommit()
                    .getId();
            if (mr.getState().equals(Constants.MergeRequestState.OPENED.toString())) {
                listener.getLogger().format("Current revision of merge request #%s is %s%n", h.getId(), mr.getSha());
                return new MergeRequestSCMRevision(
                        h,
                        new BranchSCMRevision(h.getTarget(), targetSha),
                        new BranchSCMRevision(new BranchSCMHead(h.getOriginName()), mr.getSha()));
            } else {
                listener.getLogger().format("Merge request #%s is CLOSED%n", h.getId());
                return null;
            }
        } else if (head instanceof GitLabTagSCMHead) {
            listener.getLogger().format("Querying the current revision of tag %s...%n", head.getName());
            String revision = gitLabApi
                    .getTagsApi()
                    .getTag(gitlabProject, head.getName())
                    .getCommit()
                    .getId();
            listener.getLogger().format("Current revision of tag %s is %s%n", head.getName(), revision);
            return new GitTagSCMRevision((GitLabTagSCMHead) head, revision);
        } else {
            listener.getLogger()
                    .format(
                            "Unknown head: %s of type %s%n",
                            head.getName(), head.getClass().getName());
            return null;
        }
    }

    @Override
    protected void retrieve(
            SCMSourceCriteria criteria,
            @NonNull SCMHeadObserver observer,
            SCMHeadEvent<?> event,
            @NonNull TaskListener listener)
            throws IOException, InterruptedException {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<?> future = null;
        AtomicReference<GitLabApi> activeApi = new AtomicReference<>();
        AtomicBoolean cancelled = new AtomicBoolean();
        AtomicBoolean apiClosed = new AtomicBoolean();
        Object retrievalLock = new Object();
        SCMHeadObserver cancellableObserver = new SCMHeadObserver() {
            @Override
            public void observe(SCMHead head, SCMRevision revision) throws IOException, InterruptedException {
                synchronized (retrievalLock) {
                    if (!cancelled.get()) {
                        observer.observe(head, revision);
                    }
                }
            }

            @Override
            public boolean isObserving() {
                synchronized (retrievalLock) {
                    return !cancelled.get() && observer.isObserving();
                }
            }

            @Override
            public Set<SCMHead> getIncludes() {
                synchronized (retrievalLock) {
                    return cancelled.get() ? Set.of() : observer.getIncludes();
                }
            }
        };
        boolean ownerSavedOnFailure = false;
        try {
            Authentication auth = Jenkins.getAuthentication2();
            future = executor.submit(() -> {
                try (ACLContext aclCtx = ACL.as2(auth)) {
                    GitLabApi gitLabApi = registerApi(createGitLabApi(), activeApi, cancelled, apiClosed);
                    if (cancelled.get()) {
                        return null;
                    }
                    retrieveHeads(gitLabApi, criteria, cancellableObserver, listener, retrievalLock, cancelled);
                    return null;
                }
            });

            if (indexingTimeout != null && indexingTimeout > 0) {
                future.get(indexingTimeout, TimeUnit.SECONDS);
            } else {
                future.get();
            }

        } catch (TimeoutException e) {
            cancelApiTask(future, activeApi, cancelled, apiClosed);
            listener.getLogger().println("Operation timed out while fetching data from GitLab");
            synchronized (retrievalLock) {
                saveTimestampInOwner();
            }
            ownerSavedOnFailure = true;
            throw new IOException("Operation timed out while fetching data from GitLab", e);
        } catch (InterruptedException e) {
            listener.getLogger().println("Failed to fetch latest heads");
            cancelApiTask(future, activeApi, cancelled, apiClosed);
            synchronized (retrievalLock) {
                saveTimestampInOwner();
            }
            ownerSavedOnFailure = true;
            throw e;
        } catch (ExecutionException e) {
            ownerSavedOnFailure = true;
            synchronized (retrievalLock) {
                saveTimestampInOwner();
            }
            Throwable cause = e.getCause();
            if (cause instanceof InterruptedException) {
                throw (InterruptedException) cause;
            }
            if (cause instanceof IOException) {
                throw (IOException) cause;
            }
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            listener.getLogger().println("Failed to fetch latest heads");
            throw new IOException("Failed to fetch latest heads", cause != null ? cause : e);
        } finally {
            executor.shutdown();
            synchronized (retrievalLock) {
                // Wait for any observer callback already in progress before completing cancellation.
                closeApi(activeApi, apiClosed);
                if (!ownerSavedOnFailure) {
                    saveOwner();
                }
            }
        }
    }

    private void retrieveHeads(
            GitLabApi gitLabApi,
            SCMSourceCriteria criteria,
            SCMHeadObserver observer,
            TaskListener listener,
            Object retrievalLock,
            AtomicBoolean cancelled)
            throws IOException, InterruptedException {
        try {
            try {
                getGitlabProject(gitLabApi, retrievalLock, cancelled);
            } catch (GitLabApiException e) {
                LOGGER.log(Level.WARNING, "Failed to fetch GitLab project details for " + projectPath, e);
                throw new IOException("Failed to fetch GitLab project details for " + projectPath, e);
            } catch (RuntimeException e) {
                throw e;
            }
            GitLabSCMSourceContext ctx = new GitLabSCMSourceContext(criteria, observer).withTraits(getTraits());
            try (GitLabSCMSourceRequest request = ctx.newRequest(this, listener)) {
                request.setGitLabApi(gitLabApi);
                request.setProject(gitlabProject);
                request.setMembers(getMembers(gitLabApi));
                if (request.isFetchBranches()) {
                    request.setBranches(gitLabApi.getRepositoryApi().getBranches(gitlabProject));
                }
                boolean mergeRequestsEnabled = !Boolean.FALSE.equals(gitlabProject.getMergeRequestsEnabled());
                if (request.isFetchMRs() && mergeRequestsEnabled) {
                    final boolean forkedFromProject = (gitlabProject.getForkedFromProject() != null);
                    if (!ctx.buildMRForksNotMirror() && forkedFromProject) {
                        listener.getLogger().format("%nIgnoring merge requests as project is a mirror...%n");
                    } else {
                        // If not authenticated GitLabApi cannot detect if it is a fork
                        // If `forkedFromProject` is false it doesn't mean anything
                        listener.getLogger()
                                .format(
                                        !forkedFromProject
                                                ? "%nUnable to detect if it is a mirror or not still fetching MRs anyway...%n"
                                                : "%nCollecting MRs for fork except those that target its upstream...%n");
                        Stream<MergeRequest> mrs =
                                gitLabApi
                                        .getMergeRequestApi()
                                        .getMergeRequests(gitlabProject, MergeRequestState.OPENED)
                                        .stream()
                                        .filter(mr -> mr.getSourceProjectId() != null);
                        // Patch for issue 453 - avoid an NPE if this isn't a forked project
                        if (ctx.buildMRForksNotMirror() && forkedFromProject) {
                            mrs = mrs.filter(mr -> !mr.getTargetProjectId()
                                    .equals(gitlabProject.getForkedFromProject().getId()));
                        }

                        if (ctx.alwaysIgnoreMRWorkInProgress()) {
                            mrs = mrs.filter(mr -> !mr.getWorkInProgress());
                        }

                        request.setMergeRequests(mrs.collect(Collectors.toList()));
                    }
                }
                if (request.isFetchTags()) {
                    request.setTags(gitLabApi.getTagsApi().getTags(gitlabProject));
                }
                if (request.isFetchBranches()) {
                    int count = 0;
                    listener.getLogger().format("%nChecking branches.. %n");
                    Iterable<Branch> branches = request.getBranches();
                    for (final Branch branch : branches) {
                        count++;
                        String branchName = branch.getName();
                        String sha = branch.getCommit().getId();
                        listener.getLogger()
                                .format(
                                        "%nChecking branch %s%n",
                                        HyperlinkNote.encodeTo(
                                                branchUriTemplate(gitlabProject.getWebUrl())
                                                        .set("branch", splitPath(branchName))
                                                        .expand(),
                                                branchName));
                        if (request.process(
                                new BranchSCMHead(branchName),
                                (SCMSourceRequest.RevisionLambda<BranchSCMHead, BranchSCMRevision>)
                                        head -> new BranchSCMRevision(head, sha),
                                new SCMSourceRequest.ProbeLambda<BranchSCMHead, BranchSCMRevision>() {
                                    @NonNull
                                    @Override
                                    public SCMSourceCriteria.Probe create(
                                            @NonNull BranchSCMHead head, @Nullable BranchSCMRevision revision)
                                            throws IOException {
                                        return createProbe(head, revision, gitLabApi);
                                    }
                                },
                                (SCMSourceRequest.Witness) (head, revision, isMatch) -> {
                                    if (isMatch) {
                                        listener.getLogger().format("Met criteria%n");
                                    } else {
                                        listener.getLogger().format("Does not meet criteria%n");
                                    }
                                })) {
                            listener.getLogger().format("%n%d branches were processed (query completed)%n", count);
                            return;
                        }
                    }
                    listener.getLogger().format("%n%d branches were processed%n", count);
                }
                if (request.isFetchMRs() && !request.isComplete() && mergeRequestsEnabled) {
                    int count = 0;
                    listener.getLogger().format("%nChecking merge requests..%n");
                    HashMap<Long, String> forkMrSources = new HashMap<>();
                    // Revision of each target branch, resolved once per retrieve. Most merge requests of a
                    // project share a handful of target branches, and one GET per merge request is what
                    // exhausts GitLab.com's per-user rate limit on projects with many open merge requests.
                    Map<String, String> targetShaCache = new HashMap<>();
                    // Event-driven retrieves are scoped to the merge requests of the event: the observer
                    // ignores every other head, so there is no point paying API calls for them.
                    Set<Long> requestedMrs = request.getRequestedMergeRequestNumbers();
                    if (requestedMrs != null) {
                        listener.getLogger()
                                .format(
                                        "Only inspecting the merge requests this request is scoped to: %s%n",
                                        requestedMrs.stream()
                                                .sorted()
                                                .map(iid -> "!" + iid)
                                                .collect(Collectors.joining(", ")));
                    }
                    for (MergeRequest mr : request.getMergeRequests()) {
                        synchronized (retrievalLock) {
                            if (request.isComplete()) {
                                return;
                            }
                            mergeRequestContributorCache.put(
                                    mr.getIid(),
                                    new ContributorMetadataAction(
                                            mr.getAuthor().getUsername(),
                                            mr.getAuthor().getName(),
                                            mr.getAuthor().getEmail()));
                            mergeRequestMetadataCache.put(
                                    mr.getIid(),
                                    new ObjectMetadataAction(mr.getTitle(), mr.getDescription(), mr.getWebUrl()));
                        }
                        if (requestedMrs != null && !requestedMrs.contains(mr.getIid())) {
                            continue;
                        }
                        count++;
                        listener.getLogger()
                                .format(
                                        "%nChecking merge request %s%n",
                                        HyperlinkNote.encodeTo(
                                                mergeRequestUriTemplate(gitlabProject.getWebUrl())
                                                        .set("iid", mr.getIid())
                                                        .expand(),
                                                "!" + mr.getIid()));
                        Map<Boolean, Set<ChangeRequestCheckoutStrategy>> strategies = request.getMRStrategies();
                        boolean fork = !mr.getSourceProjectId().equals(mr.getTargetProjectId());
                        String originOwner = mr.getAuthor().getUsername();
                        String originProjectPath = projectPath;
                        if (fork && !forkMrSources.containsKey(mr.getSourceProjectId())) {
                            // This is a hack to get the path with namespace of source project for forked
                            // mrs
                            try {
                                originProjectPath = gitLabApi
                                        .getProjectApi()
                                        .getProject(mr.getSourceProjectId())
                                        .getPathWithNamespace();
                                forkMrSources.put(mr.getSourceProjectId(), originProjectPath);
                            } catch (GitLabApiException e) {
                                if (e.getHttpStatus() == 404) {
                                    listener.getLogger()
                                            .format(
                                                    "%nIgnoring merge requests as source project not found, Please check permission on source repo...%n");
                                    continue;
                                } else {
                                    throw e;
                                }
                            }
                        } else if (fork) {
                            originProjectPath = forkMrSources.get(mr.getSourceProjectId());
                        }
                        String targetShaKey = mr.getTargetProjectId() + "/" + mr.getTargetBranch();
                        String targetSha = targetShaCache.get(targetShaKey);
                        if (targetSha == null) {
                            try {
                                targetSha = gitLabApi
                                        .getRepositoryApi()
                                        .getBranch(mr.getTargetProjectId(), mr.getTargetBranch())
                                        .getCommit()
                                        .getId();
                            } catch (Exception e) {
                                if (e instanceof GitLabApiException gle && gle.getHttpStatus() == 429) {
                                    // Skipping on a rate limit would silently drop this merge request (and let
                                    // a scan treat its job as orphaned): fail the whole retrieve instead.
                                    listener.getLogger()
                                            .format(
                                                    "GitLab rate limit (HTTP 429) while reading the target branch of merge request !%d; aborting instead of silently skipping merge requests%n",
                                                    mr.getIid());
                                    throw gle;
                                }
                                listener.getLogger()
                                        .format(
                                                "Failed getting TargetBranch from Merge Request: " + mr.getIid() + " ("
                                                        + mr.getTitle() + ")%n%s",
                                                e);
                                continue;
                            }
                            targetShaCache.put(targetShaKey, targetSha);
                        }
                        final String resolvedTargetSha = targetSha;
                        LOGGER.log(
                                Level.FINE,
                                String.format(
                                        "%s -> %s",
                                        originOwner, (request.isMember(originOwner) ? "Trusted" : "Untrusted")));
                        for (ChangeRequestCheckoutStrategy strategy : strategies.get(fork)) {
                            if (request.process(
                                    new MergeRequestSCMHead(
                                            "MR-" + mr.getIid()
                                                    + (strategies.get(fork).size() > 1
                                                            ? "-"
                                                                    + strategy.name()
                                                                            .toLowerCase(Locale.ENGLISH)
                                                            : ""),
                                            mr.getIid(),
                                            new BranchSCMHead(mr.getTargetBranch()),
                                            strategy,
                                            fork ? new SCMHeadOrigin.Fork(originProjectPath) : SCMHeadOrigin.DEFAULT,
                                            originOwner,
                                            originProjectPath,
                                            mr.getSourceBranch(),
                                            mr.getTitle()),
                                    (SCMSourceRequest.RevisionLambda<MergeRequestSCMHead, MergeRequestSCMRevision>)
                                            head -> new MergeRequestSCMRevision(
                                                    head,
                                                    new BranchSCMRevision(
                                                            head.getTarget(),
                                                            resolvedTargetSha // Latest revision of target branch
                                                            ),
                                                    new BranchSCMRevision(
                                                            new BranchSCMHead(head.getOriginName()), mr.getSha())),
                                    new SCMSourceRequest.ProbeLambda<MergeRequestSCMHead, MergeRequestSCMRevision>() {
                                        @NonNull
                                        @Override
                                        public SCMSourceCriteria.Probe create(
                                                @NonNull MergeRequestSCMHead head,
                                                @Nullable MergeRequestSCMRevision revision)
                                                throws IOException, InterruptedException {
                                            boolean isTrusted = request.isTrusted(head);
                                            if (!isTrusted) {
                                                listener.getLogger().format("(not from a trusted source)%n");
                                            }
                                            return createProbe(
                                                    isTrusted ? head : head.getTarget(), revision, gitLabApi);
                                        }
                                    },
                                    (SCMSourceRequest.Witness) (head, revision, isMatch) -> {
                                        if (isMatch) {
                                            listener.getLogger().format("Met criteria%n");
                                        } else {
                                            listener.getLogger().format("Does not meet criteria%n");
                                        }
                                    })) {
                                listener.getLogger()
                                        .format("%n%d merge requests were processed (query completed)%n", count);
                                return;
                            }
                        }
                    }
                    listener.getLogger().format("%n%d merge requests were processed%n", count);
                }
                if (request.isFetchTags()) {
                    int count = 0;
                    listener.getLogger().format("%nChecking tags..%n");
                    Iterable<Tag> tags = request.getTags();
                    for (Tag tag : tags) {
                        count++;
                        String tagName = tag.getName();
                        Long tagDate = tag.getCommit().getCommittedDate().getTime();
                        String sha = tag.getCommit().getId();
                        listener.getLogger()
                                .format(
                                        "%nChecking tag %s%n",
                                        HyperlinkNote.encodeTo(
                                                tagUriTemplate(gitlabProject.getWebUrl())
                                                        .set("tag", splitPath(tag.getName()))
                                                        .expand(),
                                                tag.getName()));
                        GitLabTagSCMHead head = new GitLabTagSCMHead(tagName, tagDate);
                        if (request.process(
                                head,
                                new GitTagSCMRevision(head, sha),
                                new SCMSourceRequest.ProbeLambda<GitLabTagSCMHead, GitTagSCMRevision>() {
                                    @NonNull
                                    @Override
                                    public SCMSourceCriteria.Probe create(
                                            @NonNull GitLabTagSCMHead head, @Nullable GitTagSCMRevision revision)
                                            throws IOException {
                                        return createProbe(head, revision, gitLabApi);
                                    }
                                },
                                (SCMSourceRequest.Witness) (head1, revision, isMatch) -> {
                                    if (isMatch) {
                                        listener.getLogger().format("Met criteria%n");
                                    } else {
                                        listener.getLogger().format("Does not meet criteria%n");
                                    }
                                })) {
                            listener.getLogger().format("%n%d tags were processed (query completed)%n", count);
                            return;
                        }
                    }
                    listener.getLogger().format("%n%d tags were processed (query completed)%n", count);
                }
            }
        } catch (GitLabApiException e) {
            LOGGER.log(Level.WARNING, "Exception caught:" + e, e);
            throw new IOException("Failed to fetch latest heads", e);
        }
    }

    @Override
    protected SCMRevision retrieve(@NonNull String thingName, @NonNull TaskListener listener)
            throws IOException, InterruptedException {
        SCMHeadObserver.Named baptist = SCMHeadObserver.named(thingName);
        retrieve(null, baptist, null, listener);
        return baptist.result();
    }

    @NonNull
    @Override
    protected Set<String> retrieveRevisions(@NonNull TaskListener listener) throws IOException, InterruptedException {
        // don't pass through to git, instead use the super.super behaviour
        Set<String> revisions = new HashSet<>();
        for (SCMHead head : retrieve(listener)) {
            revisions.add(head.getName());
        }
        return revisions;
    }

    @NonNull
    @Override
    protected List<Action> retrieveActions(SCMSourceEvent event, @NonNull TaskListener listener) throws IOException {
        if (indexingTimeout != null && indexingTimeout > 0) {
            listener.getLogger()
                    .println("Starting Gitlab Indexing: #Gitlab Server: " + serverName + " #Timeout: "
                            + indexingTimeout);
        } else {
            listener.getLogger().println("Starting Gitlab Indexing: #Gitlab Server: " + serverName + " #Timeout: N/A");
        }

        List<Action> result = new ArrayList<>();
        try {
            getGitlabProject();
        } catch (GitLabApiException e) {
            LOGGER.log(Level.WARNING, "Failed to fetch GitLab project details for " + projectPath, e);
            saveTimestampInOwner();
            throw new IOException("Failed to fetch GitLab project details for " + projectPath, e);
        } catch (RuntimeException e) {
            saveTimestampInOwner();
            throw e;
        }
        GitLabSCMSourceContext ctx = new GitLabSCMSourceContext(null, SCMHeadObserver.none()).withTraits(traits);
        String projectUrl = gitlabProject.getWebUrl();
        String name = StringUtils.isBlank(projectName) ? gitlabProject.getNameWithNamespace() : projectName;
        result.add(new ObjectMetadataAction(name, gitlabProject.getDescription(), projectUrl));
        String avatarUrl = gitlabProject.getAvatarUrl();
        if (!ctx.projectAvatarDisabled() && StringUtils.isNotBlank(avatarUrl)) {
            result.add(new GitLabAvatar(avatarUrl, getServerName()));
        }
        result.add(GitLabLink.toProject(projectUrl));
        return result;
    }

    @NonNull
    @Override
    protected List<Action> retrieveActions(@NonNull SCMHead head, SCMHeadEvent event, @NonNull TaskListener listener)
            throws IOException {
        Object timeoutDisplay = (indexingTimeout != null && indexingTimeout > 0) ? indexingTimeout : "N/A";
        listener.getLogger()
                .println(String.format(
                        "Starting Gitlab Indexing: #Gitlab Server: %s #Timeout: %s", serverName, timeoutDisplay));

        try {
            getGitlabProject();
        } catch (GitLabApiException e) {
            LOGGER.log(Level.WARNING, "Failed to fetch GitLab project details for " + projectPath, e);
            saveTimestampInOwner();
            throw new IOException("Failed to fetch GitLab project details for " + projectPath, e);
        } catch (RuntimeException e) {
            saveTimestampInOwner();
            throw e;
        }
        List<Action> result = new ArrayList<>();
        if (head instanceof BranchSCMHead) {
            String branchUrl = branchUriTemplate(gitlabProject.getWebUrl())
                    .set("branch", head.getName())
                    .expand();
            result.add(new ObjectMetadataAction(null, null, branchUrl));
            result.add(GitLabLink.toBranch(branchUrl));
            if (head.getName().equals(gitlabProject.getDefaultBranch())) {
                result.add(new PrimaryInstanceMetadataAction());
            }
        } else if (head instanceof MergeRequestSCMHead) {
            long iid = Long.parseLong(((MergeRequestSCMHead) head).getId());
            String mergeUrl = mergeRequestUriTemplate(gitlabProject.getWebUrl())
                    .set("iid", iid)
                    .expand();
            ObjectMetadataAction metadataAction = mergeRequestMetadataCache.get(iid);
            if (metadataAction == null) {
                // best effort
                metadataAction = new ObjectMetadataAction(null, null, mergeUrl);
            }
            result.add(metadataAction);
            ContributorMetadataAction contributor = mergeRequestContributorCache.get(iid);
            if (contributor != null) {
                result.add(contributor);
            }
            result.add(GitLabLink.toMergeRequest(mergeUrl));
        } else if (head instanceof GitLabTagSCMHead) {
            String tagUrl = tagUriTemplate(gitlabProject.getWebUrl())
                    .set("tag", head.getName())
                    .expand();
            result.add(new ObjectMetadataAction(null, null, tagUrl));
            result.add(GitLabLink.toTag(tagUrl));
        }
        return result;
    }

    @NonNull
    @Override
    public SCM build(@NonNull SCMHead head, SCMRevision revision) {
        return new GitLabSCMBuilder(this, head, revision).withTraits(traits).build();
    }

    @NonNull
    @Override
    public SCMRevision getTrustedRevision(@NonNull SCMRevision revision, @NonNull TaskListener listener) {
        if (revision instanceof MergeRequestSCMRevision) {
            MergeRequestSCMHead head = (MergeRequestSCMHead) revision.getHead();
            if (SCMHeadOrigin.Default.class.isAssignableFrom(head.getOrigin().getClass())) {
                return revision;
            } else if (SCMHeadOrigin.Fork.class.isAssignableFrom(
                    head.getOrigin().getClass())) {
                try (GitLabSCMSourceRequest request = new GitLabSCMSourceContext(null, SCMHeadObserver.none())
                        .withTraits(traits)
                        .newRequest(this, listener)) {
                    request.setMembers(getMembers());
                    boolean isTrusted = request.isTrusted(head);
                    LOGGER.log(
                            Level.FINEST,
                            String.format("Trusted Revision: %s -> %s", head.getOriginOwner(), isTrusted));
                    if (isTrusted) {
                        return revision;
                    }
                } catch (IOException | InterruptedException e) {
                    LOGGER.log(Level.SEVERE, "Exception caught: " + e, e);
                }
            }
            MergeRequestSCMRevision rev = (MergeRequestSCMRevision) revision;
            listener.getLogger()
                    .format(
                            "Loading trusted files from target branch %s at %s rather than %s%n",
                            head.getTarget().getName(), rev.getBaseHash(), rev.getHeadHash());
            return new SCMRevisionImpl(head.getTarget(), rev.getBaseHash());
        }
        return revision;
    }

    @NonNull
    @Override
    protected List<Action> retrieveActions(
            @NonNull SCMRevision revision, SCMHeadEvent event, @NonNull TaskListener listener)
            throws IOException, InterruptedException {
        List<Action> actions = new ArrayList<>();
        if (revision instanceof SCMRevisionImpl) {
            String hash = ((SCMRevisionImpl) revision).getHash();
            String commitUrl = commitUriTemplate(gitlabProject.getWebUrl())
                    .set("hash", hash)
                    .expand();
            actions.add(GitLabLink.toCommit(commitUrl));
        }

        if (event instanceof AbstractGitLabSCMHeadEvent) {
            actions.add(new GitLabSCMCauseAction(((AbstractGitLabSCMHeadEvent) event).getCause()));
        }

        return actions;
    }

    @NonNull
    @Override
    protected SCMProbe createProbe(@NonNull final SCMHead head, SCMRevision revision) throws IOException {
        return createProbe(head, revision, createGitLabApi());
    }

    private SCMProbe createProbe(@NonNull final SCMHead head, SCMRevision revision, GitLabApi gitLabApi)
            throws IOException {
        try {
            GitLabSCMFileSystem.BuilderImpl builder =
                    ExtensionList.lookup(SCMFileSystem.Builder.class).get(GitLabSCMFileSystem.BuilderImpl.class);
            if (builder == null) {
                throw new AssertionError();
            }
            try {
                getGitlabProject(gitLabApi);
            } catch (GitLabApiException e) {
                LOGGER.log(Level.WARNING, "Failed to fetch GitLab project details for " + projectPath, e);
                throw new IOException("Failed to fetch GitLab project details for " + projectPath, e);
            }
            final SCMFileSystem fs = builder.build(head, revision, gitLabApi, projectPath);
            return new SCMProbe() {
                @NonNull
                @Override
                public SCMProbeStat stat(@NonNull String path) throws IOException {
                    try {
                        return SCMProbeStat.fromType(fs.child(path).getType());
                    } catch (InterruptedException e) {
                        throw new IOException("Interrupted", e);
                    }
                }

                @Override
                public void close() throws IOException {
                    Objects.requireNonNull(fs).close();
                }

                @Override
                public String name() {
                    return head.getName();
                }

                @Override
                public long lastModified() {
                    try {
                        return fs != null ? fs.lastModified() : 0;
                    } catch (IOException | InterruptedException e) {
                        return 0L;
                    }
                }

                @Override
                public SCMFile getRoot() {
                    return fs != null ? fs.getRoot() : null;
                }
            };
        } catch (InterruptedException e) {
            throw new IOException(e);
        }
    }

    @Override
    public void afterSave() {
        GitLabServer server = GitLabServers.get().findServer(getServerName());
        // Only register webhooks in the case webhooks wants to be managed in
        // the jenkins instance.
        if (server != null && server.isManageWebHooks()) {
            GitLabSCMSourceContext ctx = new GitLabSCMSourceContext(null, SCMHeadObserver.none())
                    .withTraits(
                            new GitLabSCMNavigatorContext().withTraits(traits).traits());
            GitLabHookRegistration webhookMode = ctx.webhookRegistration();
            GitLabHookRegistration systemhookMode = ctx.systemhookRegistration();
            GitLabHookCreator.register(this, webhookMode, systemhookMode);
        }
    }

    public StandardCredentials credentials() {
        List<StandardCredentials> list = new ArrayList<>();
        list.addAll(lookupCredentials(
                PersonalAccessToken.class,
                getOwner(),
                Jenkins.getAuthentication(),
                fromUri(getServerUrlFromName(serverName)).build()));
        list.addAll(lookupCredentials(
                GroupAccessToken.class,
                getOwner(),
                Jenkins.getAuthentication(),
                fromUri(getServerUrlFromName(serverName)).build()));
        return CredentialsMatchers.firstOrNull(list, GitLabServer.CREDENTIALS_MATCHER);
    }

    @Symbol("gitlab")
    @Extension
    public static class DescriptorImpl extends SCMSourceDescriptor implements IconSpec {

        @Override
        public String getIconClassName() {
            return ICON_GITLAB;
        }

        @NonNull
        public String getDisplayName() {
            return Messages.GitLabSCMSource_DisplayName();
        }

        @Override
        public String getPronoun() {
            return Messages.GitLabSCMSource_Pronoun();
        }

        public String getSelectedServer(@QueryParameter String serverName) {
            return serverName;
        }

        public ListBoxModel doFillServerNameItems(
                @AncestorInPath SCMSourceOwner context, @QueryParameter String serverName) {
            if (context == null) {
                if (!Jenkins.get().hasPermission(Jenkins.MANAGE)) {
                    // must have admin if you want the list without a context
                    ListBoxModel result = new ListBoxModel();
                    result.add(serverName);
                    return result;
                }
            } else {
                if (!context.hasPermission(Item.EXTENDED_READ)) {
                    // must be able to read the configuration the list
                    ListBoxModel result = new ListBoxModel();
                    result.add(serverName);
                    return result;
                }
            }
            return GitLabServers.get().getServerItems();
        }

        @POST
        public FormValidation doCheckCredentialsId(
                @AncestorInPath SCMSourceOwner context,
                @QueryParameter String serverName,
                @QueryParameter String value) {
            if (context == null) {
                if (!Jenkins.get().hasPermission(Jenkins.MANAGE)) {
                    return FormValidation.ok();
                }
            } else {
                if (!context.hasPermission(Item.EXTENDED_READ)
                        && !context.hasPermission(CredentialsProvider.USE_ITEM)) {
                    return FormValidation.ok();
                }
            }
            if (StringUtils.isBlank(serverName)) {
                return FormValidation.ok();
            }
            GitLabServer server = GitLabServers.get().findServer(serverName);
            if (server == null) {
                return FormValidation.ok();
            }
            if (StringUtils.isBlank(value)) {
                return FormValidation.warning(Messages.GitLabSCMSource_credentialsRecommended());
            }
            List<DomainRequirement> domainRequirements =
                    fromUri(server.getServerUrl()).build();
            CredentialsMatcher matcher = CredentialsMatchers.allOf(
                    CredentialsMatchers.withId(value),
                    CredentialsMatchers.anyOf(GitClient.CREDENTIALS_MATCHER, GitLabServer.CREDENTIALS_MATCHER));
            ListBoxModel credentials;
            if (context == null) {
                credentials = CredentialsProvider.listCredentialsInItemGroup(
                        StandardCredentials.class, Jenkins.get(), ACL.SYSTEM2, domainRequirements, matcher);
            } else {
                Authentication authentication = context instanceof Queue.Task
                        ? ((Queue.Task) context).getDefaultAuthentication2()
                        : ACL.SYSTEM2;
                if (context instanceof ItemGroup<?> group) {
                    credentials = CredentialsProvider.listCredentialsInItemGroup(
                            StandardCredentials.class, group, authentication, domainRequirements, matcher);
                } else {
                    credentials = CredentialsProvider.listCredentialsInItem(
                            StandardCredentials.class, context, authentication, domainRequirements, matcher);
                }
            }
            if (credentials.isEmpty()) {
                return FormValidation.error(Messages.GitLabSCMSource_selectedCredentialsMissing());
            }
            return FormValidation.ok();
        }

        public ListBoxModel doFillCredentialsIdItems(
                @AncestorInPath SCMSourceOwner context,
                @QueryParameter String serverName,
                @QueryParameter String credentialsId) {
            StandardListBoxModel result = new StandardListBoxModel();
            if (context == null) {
                // must have admin if you want the list without a context
                if (!Jenkins.get().hasPermission(Jenkins.MANAGE)) {
                    result.includeCurrentValue(credentialsId);
                    return result;
                }
            } else {
                if (!context.hasPermission(Item.EXTENDED_READ)
                        && !context.hasPermission(CredentialsProvider.USE_ITEM)) {
                    // must be able to read the configuration or use the item credentials if you
                    // want the list
                    result.includeCurrentValue(credentialsId);
                    return result;
                }
            }
            result.includeEmptyValue();
            result.includeMatchingAs(
                    context instanceof Queue.Task ? ((Queue.Task) context).getDefaultAuthentication() : ACL.SYSTEM,
                    context,
                    StandardUsernameCredentials.class,
                    fromUri(getServerUrlFromName(serverName)).build(),
                    CredentialsMatchers.anyOf(GitClient.CREDENTIALS_MATCHER, GitLabServer.CREDENTIALS_MATCHER));
            return result;
        }

        public long getProjectId(
                @AncestorInPath SCMSourceOwner context,
                @QueryParameter String projectPath,
                @QueryParameter String credentialsId,
                @QueryParameter String serverName) {
            List<GitLabServer> gitLabServers = GitLabServers.get().getServers();
            if (gitLabServers.size() == 0) {
                return -1;
            }
            try {
                GitLabApi gitLabApi;
                if (StringUtils.isBlank(serverName)) {
                    gitLabApi = apiBuilder(context, gitLabServers.get(0).getName(), credentialsId);
                } else {
                    gitLabApi = apiBuilder(context, serverName, credentialsId);
                }
                if (StringUtils.isNotBlank(projectPath)) {
                    return gitLabApi.getProjectApi().getProject(projectPath).getId();
                }
            } catch (GitLabApiException e) {
                return -1;
            }
            return -1;
        }

        public ListBoxModel doFillProjectPathItems(
                @AncestorInPath SCMSourceOwner context,
                @QueryParameter String credentialsId,
                @QueryParameter String serverName,
                @QueryParameter String projectOwner) {
            if (context == null) {
                if (!Jenkins.get().hasPermission(Jenkins.MANAGE)) {
                    // must have admin if you want the list without a context
                    return new StandardListBoxModel().includeEmptyValue();
                }
            } else {
                if (!context.hasPermission(Item.EXTENDED_READ)
                        && !context.hasPermission(CredentialsProvider.USE_ITEM)) {
                    // must be able to read the configuration or use the item credentials if you
                    // want the list, same bar as the sibling serverName/credentialsId dropdowns
                    return new StandardListBoxModel().includeEmptyValue();
                }
            }
            List<GitLabServer> gitLabServers = GitLabServers.get().getServers();
            if (gitLabServers.size() == 0) {
                return new StandardListBoxModel().includeEmptyValue();
            }
            ListBoxModel result = new ListBoxModel();
            try {
                GitLabApi gitLabApi;
                if (serverName.equals("")) {
                    gitLabApi = apiBuilder(context, gitLabServers.get(0).getName(), credentialsId);
                } else {
                    gitLabApi = apiBuilder(context, serverName, credentialsId);
                }

                if (projectOwner.equals("")) {
                    return new StandardListBoxModel().includeEmptyValue();
                }
                try {
                    for (Project p : gitLabApi.getGroupApi().getProjects(projectOwner)) {
                        result.add(p.getPathWithNamespace());
                    }
                } catch (GitLabApiException e) {
                    for (Project p : gitLabApi
                            .getProjectApi()
                            .getUserProjects(projectOwner, new ProjectFilter().withOwned(true))) {
                        result.add(p.getPathWithNamespace());
                    }
                }
                return result;
            } catch (GitLabApiException e) {
                LOGGER.log(Level.WARNING, "Exception caught:" + e, e);
                return new StandardListBoxModel().includeEmptyValue();
            }
        }

        public List<NamedArrayList<? extends SCMTraitDescriptor<?>>> getTraitsDescriptorLists() {
            List<SCMTraitDescriptor<?>> all = new ArrayList<>();
            all.addAll(SCMSourceTrait._for(this, GitLabSCMSourceContext.class, null));
            all.addAll(SCMSourceTrait._for(this, null, GitLabSCMBuilder.class));
            Set<SCMTraitDescriptor<?>> dedup = new HashSet<>();
            for (Iterator<SCMTraitDescriptor<?>> iterator = all.iterator(); iterator.hasNext(); ) {
                SCMTraitDescriptor<?> d = iterator.next();
                if (dedup.contains(d) || d instanceof GitBrowserSCMSourceTrait.DescriptorImpl) {
                    // remove any we have seen already and ban the browser configuration as it will
                    // always be github
                    iterator.remove();
                } else {
                    dedup.add(d);
                }
            }
            List<NamedArrayList<? extends SCMTraitDescriptor<?>>> result = new ArrayList<>();
            NamedArrayList.select(
                    all,
                    "Projects",
                    new NamedArrayList.Predicate<SCMTraitDescriptor<?>>() {
                        @Override
                        public boolean test(SCMTraitDescriptor<?> scmTraitDescriptor) {
                            return scmTraitDescriptor instanceof SCMNavigatorTraitDescriptor;
                        }
                    },
                    true,
                    result);
            NamedArrayList.select(
                    all,
                    "Within project",
                    NamedArrayList.anyOf(
                            NamedArrayList.withAnnotation(Discovery.class),
                            NamedArrayList.withAnnotation(Selection.class)),
                    true,
                    result);
            NamedArrayList.select(all, "Additional", null, true, result);
            return result;
        }

        @NonNull
        public List<SCMSourceTrait> getTraitsDefaults() {
            return Arrays.<SCMSourceTrait>asList( // TODO finalize
                    new BranchDiscoveryTrait(true, false),
                    new OriginMergeRequestDiscoveryTrait(EnumSet.of(ChangeRequestCheckoutStrategy.MERGE)),
                    new ForkMergeRequestDiscoveryTrait(
                            EnumSet.of(ChangeRequestCheckoutStrategy.MERGE),
                            new ForkMergeRequestDiscoveryTrait.TrustPermission(),
                            false),
                    new WebhookListenerBuildConditionsTrait());
        }

        @NonNull
        @Override
        protected SCMHeadCategory[] createCategories() {
            return new SCMHeadCategory[] {
                new UncategorizedSCMHeadCategory(Messages._GitLabSCMSource_UncategorizedCategory()),
                new ChangeRequestSCMHeadCategory(Messages._GitLabSCMSource_ChangeRequestCategory()),
                new TagSCMHeadCategory(Messages._GitLabSCMSource_TagCategory())
            };
        }
    }

    @SuppressFBWarnings(
            value = "RCN_REDUNDANT_NULLCHECK_OF_NONNULL_VALUE",
            justification = "Known to be null during deserialization")
    private Object readResolve() {
        if (mergeRequestMetadataCache == null) {
            mergeRequestMetadataCache = new ConcurrentHashMap<>();
        }
        if (mergeRequestContributorCache == null) {
            mergeRequestContributorCache = new ConcurrentHashMap<>();
        }
        return this;
    }
}
