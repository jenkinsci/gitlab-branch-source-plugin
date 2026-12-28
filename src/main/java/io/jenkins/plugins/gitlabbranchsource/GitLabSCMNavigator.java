package io.jenkins.plugins.gitlabbranchsource;

import static com.cloudbees.plugins.credentials.CredentialsProvider.lookupCredentials;
import static com.cloudbees.plugins.credentials.domains.URIRequirementBuilder.fromUri;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper.apiBuilder;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper.getPrivateTokenAsPlainText;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper.getProxyConfig;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper.getServerUrl;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper.getServerUrlFromName;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabIcons.ICON_GITLAB;
import static io.jenkins.plugins.gitlabbranchsource.helpers.GitLabIcons.iconFilePathPattern;

import com.cloudbees.plugins.credentials.CredentialsMatcher;
import com.cloudbees.plugins.credentials.CredentialsMatchers;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardCredentials;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.cloudbees.plugins.credentials.domains.DomainRequirement;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.Util;
import hudson.console.HyperlinkNote;
import hudson.model.Action;
import hudson.model.Item;
import hudson.model.ItemGroup;
import hudson.model.Queue;
import hudson.model.TaskListener;
import hudson.security.ACL;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.gitlabbranchsource.helpers.GitLabAvatar;
import io.jenkins.plugins.gitlabbranchsource.helpers.GitLabGroup;
import io.jenkins.plugins.gitlabbranchsource.helpers.GitLabLink;
import io.jenkins.plugins.gitlabbranchsource.helpers.GitLabOwner;
import io.jenkins.plugins.gitlabbranchsource.helpers.GitLabUser;
import io.jenkins.plugins.gitlabserverconfig.credentials.helpers.GitLabCredentialMatcher;
import io.jenkins.plugins.gitlabserverconfig.servers.GitLabServer;
import io.jenkins.plugins.gitlabserverconfig.servers.GitLabServers;
import jakarta.inject.Inject;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import jenkins.model.Jenkins;
import jenkins.plugins.git.traits.GitBrowserSCMSourceTrait;
import jenkins.scm.api.SCMHeadEvent;
import jenkins.scm.api.SCMHeadObserver;
import jenkins.scm.api.SCMNavigator;
import jenkins.scm.api.SCMNavigatorDescriptor;
import jenkins.scm.api.SCMNavigatorEvent;
import jenkins.scm.api.SCMNavigatorOwner;
import jenkins.scm.api.SCMSourceObserver;
import jenkins.scm.api.SCMSourceOwner;
import jenkins.scm.api.metadata.ObjectMetadataAction;
import jenkins.scm.api.trait.SCMNavigatorRequest.Witness;
import jenkins.scm.api.trait.SCMNavigatorTrait;
import jenkins.scm.api.trait.SCMNavigatorTraitDescriptor;
import jenkins.scm.api.trait.SCMSourceTrait;
import jenkins.scm.api.trait.SCMTrait;
import jenkins.scm.api.trait.SCMTraitDescriptor;
import jenkins.scm.impl.form.NamedArrayList;
import jenkins.scm.impl.trait.Discovery;
import jenkins.scm.impl.trait.Selection;
import org.apache.commons.lang3.StringUtils;
import org.gitlab4j.api.GitLabApi;
import org.gitlab4j.api.GitLabApiException;
import org.gitlab4j.api.models.GroupProjectsFilter;
import org.gitlab4j.api.models.Project;
import org.gitlab4j.api.models.ProjectFilter;
import org.jenkins.ui.icon.IconSpec;
import org.jenkinsci.Symbol;
import org.jenkinsci.plugins.gitclient.GitClient;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;
import org.springframework.security.core.Authentication;

public class GitLabSCMNavigator extends SCMNavigator {

    public static final Logger LOGGER = Logger.getLogger(GitLabSCMNavigator.class.getName());
    /**
     * The owner of the projects to navigate.
     */
    private final String projectOwner;
    /**
     * The GitLab server name configured in Jenkins.
     */
    private String serverName;
    /**
     * The default credentials to use for checking out).
     */
    private String credentialsId;

    /**
     * The behavioral traits to apply.
     */
    private List<SCMTrait<? extends SCMTrait<?>>> traits;

    /**
     * The path with namespace of Navigator projects.
     */
    private HashSet<String> navigatorProjects = new HashSet<>();

    /**
     * To store if project owner is group
     */
    private boolean isGroup;

    /**
     * To store if navigator should include subgroup projects
     */
    private boolean wantSubGroupProjects;

    private transient GitLabOwner gitlabOwner; // TODO check if a better data structure can be used

    @DataBoundConstructor
    public GitLabSCMNavigator(String projectOwner) {
        this.projectOwner = projectOwner;
        this.traits = new ArrayList<>();
    }

    public static String getProjectOwnerFromNamespace(String projectPathWithNamespace) {
        int namespaceLength = projectPathWithNamespace.lastIndexOf("/");
        return projectPathWithNamespace.substring(0, namespaceLength);
    }

    public HashSet<String> getNavigatorProjects() {
        return navigatorProjects;
    }

    public boolean isGroup() {
        return isGroup;
    }

    public boolean isWantSubGroupProjects() {
        return wantSubGroupProjects;
    }

    public String getCredentialsId() {
        return credentialsId;
    }

    @DataBoundSetter
    public void setCredentialsId(String credentialsId) {
        this.credentialsId = credentialsId;
    }

    public String getServerName() {
        return serverName;
    }

    @DataBoundSetter
    public void setServerName(String serverName) {
        this.serverName = serverName;
    }

    public String getProjectOwner() {
        return projectOwner;
    }

    /**
     * Gets the behavioral traits that are applied to this navigator and any {@link
     * GitLabSCMSource} instances it discovers.
     *
     * @return the behavioral traits.
     */
    @NonNull
    public List<SCMTrait<? extends SCMTrait<?>>> getTraits() {
        return Collections.unmodifiableList(traits);
    }

    /**
     * Sets the behavioral traits that are applied to this navigator and any {@link
     * GitLabSCMSource} instances it discovers. The new traits will take affect on
     * the next
     * navigation through any of the {@link #visitSources(SCMSourceObserver)}
     * overloads or {@link
     * #visitSource(String, SCMSourceObserver)}.
     *
     * @param traits the new behavioral traits.
     */
    @DataBoundSetter
    public void setTraits(@CheckForNull SCMTrait[] traits) {
        this.traits = new ArrayList<>();
        if (traits != null) {
            for (SCMTrait trait : traits) {
                this.traits.add(trait);
            }
        }
    }

    private GitLabOwner getGitlabOwner(SCMNavigatorOwner owner) {
        if (gitlabOwner == null) {
            getGitlabOwner(apiBuilder(owner, serverName, credentialsId));
        }
        return gitlabOwner;
    }

    private GitLabOwner getGitlabOwner(GitLabApi gitLabApi) {
        if (gitlabOwner == null) {
            gitlabOwner = GitLabOwner.fetchOwner(gitLabApi, projectOwner);
        }
        return gitlabOwner;
    }

    /**
     * Sets the behavioral traits that are applied to this navigator and any {@link
     * GitLabSCMSource} instances it discovers. The new traits will take affect on
     * the next
     * navigation through any of the {@link #visitSources(SCMSourceObserver)}
     * overloads or {@link
     * #visitSource(String, SCMSourceObserver)}.
     *
     * @param traits the new behavioral traits.
     */
    @Override
    public void setTraits(@CheckForNull List<SCMTrait<? extends SCMTrait<?>>> traits) {
        this.traits = traits != null ? new ArrayList<>(traits) : new ArrayList<>();
    }

    @NonNull
    @Override
    protected String id() {
        return getServerUrlFromName(serverName) + "::" + projectOwner;
    }

    @Override
    public void visitSources(@NonNull final SCMSourceObserver observer) throws IOException, InterruptedException {
        visitProjects(observer, null);
    }

    /**
     * Handles an event for a project that has no sub-project (yet), e.g. a push to a repository without a
     * Jenkinsfile. The default implementation lists every project of the owner, which for large groups means
     * many slow paginated API calls per event. A GitLab event already names its project, so only that project
     * is fetched.
     */
    @Override
    public void visitSources(@NonNull SCMSourceObserver observer, @NonNull SCMHeadEvent<?> event)
            throws IOException, InterruptedException {
        String projectPath = event.getSourceName();
        if (!(event instanceof AbstractGitLabSCMHeadEvent)
                || !getNavigatorProjects().contains(projectPath)) {
            // unknown project: it may only be discoverable through a full listing
            super.visitSources(observer, event);
            return;
        }
        visitProjects(SCMSourceObserver.filter(observer, projectPath), projectPath);
    }

    /**
     * @param onlyProject path with namespace of the single project to visit, or {@code null} to visit all projects
     *                    of the {@link #projectOwner}.
     */
    private void visitProjects(@NonNull final SCMSourceObserver observer, @CheckForNull String onlyProject)
            throws IOException, InterruptedException {
        GitLabSCMNavigatorContext context = new GitLabSCMNavigatorContext().withTraits(traits);
        try (GitLabSCMNavigatorRequest request = context.newRequest(this, observer)) {
            GitLabApi gitLabApi = apiBuilder(observer.getContext(), serverName, credentialsId);
            getGitlabOwner(gitLabApi);
            boolean ownerIsUser = gitlabOwner instanceof GitLabUser;
            if (!ownerIsUser) {
                isGroup = true;
                wantSubGroupProjects = request.wantSubgroupProjects();
            }
            List<Project> projects =
                    onlyProject != null ? fetchProjectIfInScope(gitLabApi, onlyProject, ownerIsUser, request) : null;
            if (projects == null && ownerIsUser) {
                // Even returns the group projects owned by the user
                projects = gitLabApi.getProjectApi().getUserProjects(projectOwner, new ProjectFilter().withOwned(true));
            } else if (projects == null) {
                GroupProjectsFilter groupProjectsFilter = new GroupProjectsFilter();
                groupProjectsFilter.withIncludeSubGroups(wantSubGroupProjects);
                groupProjectsFilter.withShared(request.wantSharedProjects());
                // If projectOwner is a subgroup, it will only return projects in the subgroup
                projects = gitLabApi.getGroupApi().getProjects(projectOwner, groupProjectsFilter);
            }
            int count = 0;
            observer.getListener().getLogger().format("%nChecking projects...%n");
            StandardCredentials webHookCredentials = getWebHookCredentials(observer.getContext());
            GitLabApi webhookGitLabApi = null;
            String webHookUrl = null;
            if (webHookCredentials != null) {
                GitLabServer server = GitLabServers.get().findServer(serverName);
                String serverUrl = getServerUrl(server);
                webhookGitLabApi = new GitLabApi(
                        serverUrl, getPrivateTokenAsPlainText(webHookCredentials), null, getProxyConfig(serverUrl));
                webHookUrl = GitLabHookCreator.getHookUrl(server, true);
            }
            projects = projects.stream().filter(Objects::nonNull).collect(Collectors.toList());
            for (Project p : projects) {
                count++;
                String projectPathWithNamespace = p.getPathWithNamespace();
                String projectOwner = getProjectOwnerFromNamespace(projectPathWithNamespace);
                String projectName = getProjectName(gitLabApi, request.withProjectNamingStrategy(), p);
                getNavigatorProjects().add(projectPathWithNamespace);
                if (StringUtils.isEmpty(p.getDefaultBranch())) {
                    observer.getListener()
                            .getLogger()
                            .format(
                                    "%nIgnoring project with empty repository %s%n",
                                    HyperlinkNote.encodeTo(p.getWebUrl(), p.getName()));
                    continue;
                }
                if (p.getArchived() && context.isExcludeArchivedRepositories()) {
                    observer.getListener()
                            .getLogger()
                            .format(
                                    "%nIgnoring archived project %s%n",
                                    HyperlinkNote.encodeTo(p.getWebUrl(), p.getName()));
                    continue;
                }
                observer.getListener()
                        .getLogger()
                        .format("%nChecking project %s%n", HyperlinkNote.encodeTo(p.getWebUrl(), projectName));
                try {
                    GitLabServer server = GitLabServers.get().findServer(serverName);
                    if (webhookGitLabApi != null && webHookUrl != null) {
                        String secretToken = server.getSecretTokenAsPlainText();
                        if (secretToken == null) {
                            // sending 'null' to GitLab will ignore the value, when we want to update it to be empty.
                            secretToken = "";
                        }
                        observer.getListener()
                                .getLogger()
                                .format(
                                        "Web hook %s%n",
                                        GitLabHookCreator.createWebHookWhenMissing(
                                                webhookGitLabApi,
                                                projectPathWithNamespace,
                                                webHookUrl,
                                                secretToken,
                                                !server.isSkipHookSslVerification()));
                    }
                } catch (GitLabApiException e) {
                    observer.getListener().getLogger().format("Cannot set web hook: %s%n", e.getReason());
                }
                if (request.process(
                        projectName,
                        name -> new GitLabSCMSourceBuilder(
                                        getId() + "::" + projectPathWithNamespace,
                                        serverName,
                                        credentialsId,
                                        projectOwner,
                                        projectPathWithNamespace,
                                        name)
                                .withTraits(traits)
                                .build(),
                        null,
                        (Witness) (name, isMatch) -> {
                            if (isMatch) {
                                observer.getListener().getLogger().format("Proposing %s%n", name);
                            } else {
                                observer.getListener().getLogger().format("Ignoring %s%n", name);
                            }
                        })) {
                    observer.getListener().getLogger().format("%n%d projects were processed (query complete)%n", count);
                    return;
                }
            }
            observer.getListener().getLogger().format("%n%d projects were processed%n", count);
        } catch (GitLabApiException | URISyntaxException e) {
            LOGGER.log(Level.WARNING, "Exception caught:" + e, e);
            throw new IOException("Failed to visit SCM source", e);
        }
    }

    /**
     * Fetches a single project, but only if a full listing would also return it. {@link #navigatorProjects} is
     * never pruned, so a known project may since have left the discovery scope (unshared, moved, subgroup or shared
     * discovery disabled) or have become inaccessible.
     *
     * @return the project, or {@code null} when it is not (or no longer) in scope and a full listing is needed.
     */
    @CheckForNull
    private List<Project> fetchProjectIfInScope(
            GitLabApi gitLabApi, String path, boolean ownerIsUser, GitLabSCMNavigatorRequest request)
            throws GitLabApiException {
        Project project;
        try {
            project = gitLabApi.getProjectApi().getProject(path);
        } catch (GitLabApiException e) {
            if (e.getHttpStatus() == 403 || e.getHttpStatus() == 404) {
                return null;
            }
            throw e;
        }
        if (project == null || !isInScope(project, ownerIsUser, request)) {
            return null;
        }
        return Collections.singletonList(project);
    }

    private boolean isInScope(Project project, boolean ownerIsUser, GitLabSCMNavigatorRequest request) {
        String namespace =
                project.getNamespace() != null ? project.getNamespace().getFullPath() : null;
        if (namespace == null) {
            return false;
        }
        if (namespace.equalsIgnoreCase(projectOwner)) {
            return true;
        }
        if (ownerIsUser) {
            return false;
        }
        if (request.wantSubgroupProjects() && StringUtils.startsWithIgnoreCase(namespace, projectOwner + "/")) {
            return true;
        }
        return request.wantSharedProjects()
                && project.getSharedWithGroups() != null
                && project.getSharedWithGroups().stream()
                        .anyMatch(g -> projectOwner.equalsIgnoreCase(g.getGroupFullPath()));
    }

    @NonNull
    private String getProjectName(GitLabApi gitLabApi, int projectNamingStrategy, Project project)
            throws URISyntaxException {
        String fullPath = project.getPathWithNamespace();
        String projectName;
        switch (projectNamingStrategy) {
            default: // for legacy reasons default naming strategy is set to Full Project path
            case 1:
                projectName = fullPath;
                break;
            case 2:
                // Project name
                projectName = project.getNameWithNamespace()
                        .replace(
                                String.format("%s / ", getGitlabOwner(gitLabApi).getFullName()), "");
                break;
            case 3:
                // Contextual project path
                URI ownerPathUri = new URI(projectOwner);
                URI fullPathUri = new URI(fullPath);
                projectName = ownerPathUri.relativize(fullPathUri).toString();
                break;
            case 4:
                // Simple project path
                projectName = fullPath.substring(fullPath.lastIndexOf('/') + 1);
                break;
        }
        return projectName;
    }

    private StandardCredentials getWebHookCredentials(SCMSourceOwner owner) {
        StandardCredentials credentials = null;
        GitLabServer server = GitLabServers.get().findServer(getServerName());
        if (server == null) {
            return null;
        }
        GitLabSCMNavigatorContext navigatorContext = new GitLabSCMNavigatorContext().withTraits(traits);
        GitLabSCMSourceContext ctx =
                new GitLabSCMSourceContext(null, SCMHeadObserver.none()).withTraits(navigatorContext.traits());
        GitLabHookRegistration webhookMode = ctx.webhookRegistration();
        switch (webhookMode) {
            case DISABLE:
                break;
            case SYSTEM:
                if (!server.isManageWebHooks()) {
                    break;
                }
                credentials = server.getCredentials(owner);
                if (credentials == null) {
                    LOGGER.log(Level.WARNING, "No System credentials added, cannot create web hook");
                }
                break;
            case ITEM:
                credentials = credentials(owner);
                if (credentials == null) {
                    LOGGER.log(Level.WARNING, "No Item credentials added, cannot create web hook");
                }
                break;
            default:
                return null;
        }
        return credentials;
    }

    @NonNull
    @Override
    protected List<Action> retrieveActions(
            @NonNull SCMNavigatorOwner owner, SCMNavigatorEvent event, @NonNull TaskListener listener)
            throws IOException, InterruptedException {
        getGitlabOwner(owner);
        String fullName = gitlabOwner.getFullName();
        String webUrl = gitlabOwner.getWebUrl();
        String avatarUrl = gitlabOwner.getAvatarUrl();
        String description = null;
        if (gitlabOwner instanceof GitLabGroup) {
            description = ((GitLabGroup) gitlabOwner).getDescription();
        }
        List<Action> result = new ArrayList<>();
        result.add(new ObjectMetadataAction(Util.fixEmpty(fullName), description, webUrl));
        if (StringUtils.isNotBlank(avatarUrl)) {
            result.add(new GitLabAvatar(avatarUrl, getServerName()));
        }
        result.add(GitLabLink.toGroup(webUrl));
        if (StringUtils.isBlank(webUrl)) {
            listener.getLogger().println("Web URL unspecified");
        } else {
            listener.getLogger()
                    .printf(
                            "%s URL: %s%n",
                            gitlabOwner.getWord(),
                            HyperlinkNote.encodeTo(webUrl, StringUtils.defaultIfBlank(fullName, webUrl)));
        }
        return result;
    }

    @Override
    public void afterSave(@NonNull SCMNavigatorOwner owner) {
        GitLabSCMNavigatorContext navigatorContext = new GitLabSCMNavigatorContext().withTraits(traits);
        GitLabSCMSourceContext ctx =
                new GitLabSCMSourceContext(null, SCMHeadObserver.none()).withTraits(navigatorContext.traits());
        GitLabHookRegistration systemhookMode = ctx.systemhookRegistration();
        GitLabHookCreator.register(owner, this, systemhookMode);
    }

    public StandardCredentials credentials(SCMSourceOwner owner) {
        return CredentialsMatchers.firstOrNull(
                lookupCredentials(
                        StandardCredentials.class,
                        owner,
                        Jenkins.getAuthentication(),
                        fromUri(getServerUrlFromName(serverName)).build()),
                new GitLabCredentialMatcher());
    }

    @Symbol("gitlab")
    @Extension
    public static class DescriptorImpl extends SCMNavigatorDescriptor implements IconSpec {

        @Inject
        private GitLabSCMSource.DescriptorImpl delegate;

        public static FormValidation doCheckProjectOwner(
                @AncestorInPath SCMSourceOwner context,
                @QueryParameter String credentialsId,
                @QueryParameter String projectOwner,
                @QueryParameter String serverName) {
            if (context == null) {
                if (!Jenkins.get().hasPermission(Jenkins.MANAGE)) {
                    // must have admin if you want the validation without a context
                    return FormValidation.ok();
                }
            } else {
                if (!context.hasPermission(Item.EXTENDED_READ)
                        && !context.hasPermission(CredentialsProvider.USE_ITEM)) {
                    // must be able to read the configuration or use the item credentials if you
                    // want the validation
                    return FormValidation.ok();
                }
            }
            if (projectOwner.equals("")) {
                return FormValidation.ok();
            }
            GitLabApi gitLabApi = null;
            try {
                gitLabApi = apiBuilder(context, serverName, credentialsId);
                GitLabOwner gitLabOwner = GitLabOwner.fetchOwner(gitLabApi, projectOwner);
                return FormValidation.ok(projectOwner + " is a valid " + gitLabOwner.getWord());
            } catch (IllegalStateException e) {
                return FormValidation.error(e, e.getMessage());
            }
        }

        @NonNull
        @Override
        public String getDisplayName() {
            return "GitLab Group";
        }

        @Override
        public String getPronoun() {
            return "GitLab Group";
        }

        @NonNull
        @Override
        public String getDescription() {
            return "Scans a GitLab Group (or GitLab User) for all projects matching some defined markers.";
        }

        @Override
        public String getIconClassName() {
            return ICON_GITLAB;
        }

        @Override
        public String getIconFilePathPattern() {
            return iconFilePathPattern(getIconClassName());
        }

        @Override
        public SCMNavigator newInstance(String name) {
            GitLabSCMNavigator navigator = new GitLabSCMNavigator("");
            navigator.setTraits(getTraitsDefaults());
            return navigator;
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
                return FormValidation.warning(Messages.GitLabSCMNavigator_credentialsRecommended());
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
                return FormValidation.error(Messages.GitLabSCMNavigator_selectedCredentialsMissing());
            }
            return FormValidation.ok();
        }

        public ListBoxModel doFillCredentialsIdItems(
                @AncestorInPath SCMSourceOwner context,
                @QueryParameter String serverName,
                @QueryParameter String credentialsId) {
            StandardListBoxModel result = new StandardListBoxModel();
            if (context == null) {
                if (!Jenkins.get().hasPermission(Jenkins.MANAGE)) {
                    // must have admin if you want the list without a context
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
                    StandardCredentials.class,
                    fromUri(getServerUrlFromName(serverName)).build(),
                    CredentialsMatchers.anyOf(GitClient.CREDENTIALS_MATCHER, GitLabServer.CREDENTIALS_MATCHER));
            return result;
        }

        @SuppressWarnings("unused") // jelly
        public List<NamedArrayList<? extends SCMTraitDescriptor<?>>> getTraitsDescriptorLists() {
            GitLabSCMSource.DescriptorImpl sourceDescriptor =
                    Jenkins.get().getDescriptorByType(GitLabSCMSource.DescriptorImpl.class);
            List<SCMTraitDescriptor<?>> all = new ArrayList<>();
            all.addAll(SCMNavigatorTrait._for(this, GitLabSCMNavigatorContext.class, GitLabSCMSourceBuilder.class));
            all.addAll(SCMSourceTrait._for(sourceDescriptor, GitLabSCMSourceContext.class, null));
            all.addAll(SCMSourceTrait._for(sourceDescriptor, null, GitLabSCMBuilder.class));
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

        @Override
        @NonNull
        @SuppressWarnings("unused") // jelly
        public List<SCMTrait<? extends SCMTrait<?>>> getTraitsDefaults() {
            return new ArrayList<>(delegate.getTraitsDefaults());
        }
    }
}
