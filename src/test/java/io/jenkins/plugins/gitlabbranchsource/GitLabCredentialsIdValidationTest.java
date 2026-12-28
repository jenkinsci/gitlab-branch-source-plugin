package io.jenkins.plugins.gitlabbranchsource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbees.hudson.plugins.folder.Folder;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.CredentialsStore;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.domains.Domain;
import com.cloudbees.plugins.credentials.domains.HostnameSpecification;
import com.cloudbees.plugins.credentials.impl.BaseStandardCredentials;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import hudson.model.Item;
import hudson.model.ModelObject;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.util.FormValidation;
import io.jenkins.plugins.gitlabserverconfig.credentials.PersonalAccessTokenImpl;
import io.jenkins.plugins.gitlabserverconfig.servers.GitLabServer;
import io.jenkins.plugins.gitlabserverconfig.servers.GitLabServers;
import java.net.URL;
import java.util.List;
import jenkins.model.Jenkins;
import jenkins.scm.api.SCMSourceOwner;
import org.htmlunit.HttpMethod;
import org.htmlunit.WebRequest;
import org.htmlunit.WebResponse;
import org.htmlunit.util.NameValuePair;
import org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.Issue;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class GitLabCredentialsIdValidationTest {

    private static final String SERVER_NAME = "gitlab-test";
    private static final String SERVER_URL = "https://gitlab.example.com";
    private static final String USERNAME_PASSWORD_ID = "user-pass-cred";
    private static final String PAT_ID = "gitlab-pat-cred";
    private static final String DOMAIN_MATCHING_ID = "domain-matching-cred";
    private static final String DOMAIN_MISMATCH_ID = "domain-mismatch-cred";
    private static final String UNSUPPORTED_CRED_ID = "unsupported-cred";
    private static final String MISSING_CRED_ID = "does-not-exist";
    private static final String LOCAL_PROJECT_CRED_ID = "local-project-cred";
    private static final String OTHER_FOLDER_CRED_ID = "other-folder-cred";

    private static final String MANAGER_USER = "manager";
    private static final String EXTENDED_READ_USER = "extended-reader";
    private static final String USE_ITEM_USER = "cred-user";
    private static final String LOW_PRIV_USER = "lowpriv";

    private JenkinsRule r;
    private GitLabSCMNavigator.DescriptorImpl navigatorDescriptor;
    private GitLabSCMSource.DescriptorImpl sourceDescriptor;
    private WorkflowMultiBranchProject project;

    @BeforeEach
    void setUp(JenkinsRule r) throws Exception {
        this.r = r;
        GitLabServers.get().addServer(new GitLabServer(SERVER_URL, SERVER_NAME, ""));

        SystemCredentialsProvider provider = SystemCredentialsProvider.getInstance();
        provider.getCredentials()
                .add(new UsernamePasswordCredentialsImpl(
                        CredentialsScope.GLOBAL, USERNAME_PASSWORD_ID, "User/Pass", "alice", "secret"));

        PersonalAccessTokenImpl pat = new PersonalAccessTokenImpl(CredentialsScope.GLOBAL, PAT_ID, "GitLab PAT");
        pat.setToken("glpat-test-token");
        provider.getCredentials().add(pat);

        provider.getCredentials().add(new UnsupportedCredentials(UNSUPPORTED_CRED_ID));

        Domain matchingDomain = new Domain(
                "gitlab-example",
                "Matching GitLab host",
                List.of(new HostnameSpecification("gitlab.example.com", null)));
        PersonalAccessTokenImpl domainMatchingPat =
                new PersonalAccessTokenImpl(CredentialsScope.GLOBAL, DOMAIN_MATCHING_ID, "Matching domain PAT");
        domainMatchingPat.setToken("glpat-domain-matching");
        provider.getDomainCredentialsMap().put(matchingDomain, List.of(domainMatchingPat));

        Domain otherDomain = new Domain(
                "other-host", "Different host", List.of(new HostnameSpecification("other.example.org", null)));
        PersonalAccessTokenImpl domainMismatchPat =
                new PersonalAccessTokenImpl(CredentialsScope.GLOBAL, DOMAIN_MISMATCH_ID, "Other domain PAT");
        domainMismatchPat.setToken("glpat-domain-other");
        provider.getDomainCredentialsMap().put(otherDomain, List.of(domainMismatchPat));

        provider.save();

        project = r.createProject(WorkflowMultiBranchProject.class, "test-multibranch");

        r.jenkins.setSecurityRealm(r.createDummySecurityRealm());
        r.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Jenkins.MANAGE)
                .everywhere()
                .to(MANAGER_USER)
                .grant(Jenkins.READ, Item.READ, Item.EXTENDED_READ)
                .everywhere()
                .to(EXTENDED_READ_USER)
                .grant(Jenkins.READ, Item.READ, CredentialsProvider.USE_ITEM)
                .everywhere()
                .to(USE_ITEM_USER)
                .grant(Jenkins.READ, Item.READ)
                .everywhere()
                .to(LOW_PRIV_USER));

        navigatorDescriptor =
                (GitLabSCMNavigator.DescriptorImpl) r.jenkins.getDescriptorOrDie(GitLabSCMNavigator.class);
        sourceDescriptor = (GitLabSCMSource.DescriptorImpl) r.jenkins.getDescriptorOrDie(GitLabSCMSource.class);
    }

    @Test
    void blankCredentialsIdReturnsWarning() {
        for (String blank : new String[] {null, "", "   "}) {
            try (ACLContext ignored =
                    ACL.as2(User.getOrCreateByIdOrFullName(EXTENDED_READ_USER).impersonate2())) {
                FormValidation navResult = navigatorDescriptor.doCheckCredentialsId(project, SERVER_NAME, blank);
                assertEquals(FormValidation.Kind.WARNING, navResult.kind);
                assertEquals(Messages.GitLabSCMNavigator_credentialsRecommended(), navResult.getMessage());

                FormValidation srcResult = sourceDescriptor.doCheckCredentialsId(project, SERVER_NAME, blank);
                assertEquals(FormValidation.Kind.WARNING, srcResult.kind);
                assertEquals(Messages.GitLabSCMSource_credentialsRecommended(), srcResult.getMessage());
            }

            try (ACLContext ignored =
                    ACL.as2(User.getOrCreateByIdOrFullName(MANAGER_USER).impersonate2())) {
                FormValidation navNullCtx = navigatorDescriptor.doCheckCredentialsId(null, SERVER_NAME, blank);
                assertEquals(FormValidation.Kind.WARNING, navNullCtx.kind);

                FormValidation srcNullCtx = sourceDescriptor.doCheckCredentialsId(null, SERVER_NAME, blank);
                assertEquals(FormValidation.Kind.WARNING, srcNullCtx.kind);
            }
        }
    }

    @Test
    void existingMatchingCredentialsIdReturnsOk() {
        for (String credId : new String[] {USERNAME_PASSWORD_ID, PAT_ID, DOMAIN_MATCHING_ID}) {
            assertOkForBothDescriptors(project, EXTENDED_READ_USER, SERVER_NAME, credId);
            assertOkForBothDescriptors(project, USE_ITEM_USER, SERVER_NAME, credId);
            assertOkForBothDescriptors(null, MANAGER_USER, SERVER_NAME, credId);
        }
    }

    @Test
    void nonExistentOrNonMatchingCredentialsIdReturnsError() {
        for (String badCredId : new String[] {MISSING_CRED_ID, DOMAIN_MISMATCH_ID, UNSUPPORTED_CRED_ID}) {
            assertErrorForBothDescriptors(project, EXTENDED_READ_USER, SERVER_NAME, badCredId);
            assertErrorForBothDescriptors(project, USE_ITEM_USER, SERVER_NAME, badCredId);
            assertErrorForBothDescriptors(null, MANAGER_USER, SERVER_NAME, badCredId);
        }
    }

    @Issue("SECURITY-3954")
    @Test
    void missingPermissionsReturnsOkWithoutLeakingCredentialExistence() {
        for (String value : new String[] {"", PAT_ID, MISSING_CRED_ID}) {
            // Without Jenkins.MANAGE when context == null
            assertOkForBothDescriptors(null, LOW_PRIV_USER, SERVER_NAME, value);
            assertOkForBothDescriptors(null, EXTENDED_READ_USER, SERVER_NAME, value);

            // Without Item.EXTENDED_READ or CredentialsProvider.USE_ITEM when context != null
            assertOkForBothDescriptors(project, LOW_PRIV_USER, SERVER_NAME, value);
        }
    }

    @Test
    void locallyStoredItemGroupCredentialsAreResolvedAndScopedToTheirOwner() throws Exception {
        CredentialsStore projectStore = findLocalStore(project);
        assertNotNull(projectStore, "Expected a local credentials store for the multibranch project");
        PersonalAccessTokenImpl localPat =
                new PersonalAccessTokenImpl(CredentialsScope.GLOBAL, LOCAL_PROJECT_CRED_ID, "Local project PAT");
        localPat.setToken("glpat-local-project");
        projectStore.addCredentials(Domain.global(), localPat);

        Folder otherFolder = r.createProject(Folder.class, "other-folder");
        CredentialsStore otherFolderStore = findLocalStore(otherFolder);
        assertNotNull(otherFolderStore, "Expected a local credentials store for the other folder");
        PersonalAccessTokenImpl otherFolderPat =
                new PersonalAccessTokenImpl(CredentialsScope.GLOBAL, OTHER_FOLDER_CRED_ID, "Other folder PAT");
        otherFolderPat.setToken("glpat-other-folder");
        otherFolderStore.addCredentials(Domain.global(), otherFolderPat);

        // Credentials stored directly in the WorkflowMultiBranchProject (an ItemGroup) must be found
        assertOkForBothDescriptors(project, EXTENDED_READ_USER, SERVER_NAME, LOCAL_PROJECT_CRED_ID);
        assertOkForBothDescriptors(project, USE_ITEM_USER, SERVER_NAME, LOCAL_PROJECT_CRED_ID);

        // Credentials stored in an unrelated folder must NOT be visible to this project or at global scope
        assertErrorForBothDescriptors(project, EXTENDED_READ_USER, SERVER_NAME, OTHER_FOLDER_CRED_ID);
        assertErrorForBothDescriptors(null, MANAGER_USER, SERVER_NAME, LOCAL_PROJECT_CRED_ID);
        assertErrorForBothDescriptors(null, MANAGER_USER, SERVER_NAME, OTHER_FOLDER_CRED_ID);
    }

    private static CredentialsStore findLocalStore(ModelObject context) {
        for (CredentialsStore store : CredentialsProvider.lookupStores(context)) {
            if (store.getContext() == context) {
                return store;
            }
        }
        return null;
    }

    @Test
    void unknownOrBlankServerNameReturnsOk() {
        for (String badServer : new String[] {null, "", "   ", "unknown-server"}) {
            for (String value : new String[] {"", MISSING_CRED_ID}) {
                assertOkForBothDescriptors(project, EXTENDED_READ_USER, badServer, value);
                assertOkForBothDescriptors(null, MANAGER_USER, badServer, value);
            }
        }
    }

    @Test
    void endpointsRequirePostAndBindParametersOverHttp() throws Exception {
        String[] paths = {
            "job/test-multibranch/descriptorByName/" + GitLabSCMNavigator.class.getName() + "/checkCredentialsId",
            "job/test-multibranch/descriptorByName/" + GitLabSCMSource.class.getName() + "/checkCredentialsId"
        };
        try (JenkinsRule.WebClient client = r.createWebClient()) {
            client.setThrowExceptionOnFailingStatusCode(false);
            client.login(EXTENDED_READ_USER);
            for (String path : paths) {
                WebResponse getResponse = client.getPage(new WebRequest(
                                new URL(r.getURL(), path + "?serverName=" + SERVER_NAME + "&value="), HttpMethod.GET))
                        .getWebResponse();
                assertEquals(404, getResponse.getStatusCode());

                WebRequest postRequest = new WebRequest(new URL(r.getURL(), path), HttpMethod.POST);
                postRequest.setRequestParameters(
                        List.of(new NameValuePair("serverName", SERVER_NAME), new NameValuePair("value", "")));
                client.addCrumb(postRequest);
                WebResponse postResponse = client.getPage(postRequest).getWebResponse();
                assertEquals(200, postResponse.getStatusCode());
                assertTrue(postResponse.getContentAsString().contains("Credentials are recommended"));
            }
        }
    }

    private void assertOkForBothDescriptors(SCMSourceOwner context, String username, String serverName, String value) {
        try (ACLContext ignored =
                ACL.as2(User.getOrCreateByIdOrFullName(username).impersonate2())) {
            FormValidation navResult = navigatorDescriptor.doCheckCredentialsId(context, serverName, value);
            assertEquals(FormValidation.Kind.OK, navResult.kind);
            assertNull(navResult.getMessage());

            FormValidation srcResult = sourceDescriptor.doCheckCredentialsId(context, serverName, value);
            assertEquals(FormValidation.Kind.OK, srcResult.kind);
            assertNull(srcResult.getMessage());
        }
    }

    private void assertErrorForBothDescriptors(
            SCMSourceOwner context, String username, String serverName, String value) {
        try (ACLContext ignored =
                ACL.as2(User.getOrCreateByIdOrFullName(username).impersonate2())) {
            FormValidation navResult = navigatorDescriptor.doCheckCredentialsId(context, serverName, value);
            assertEquals(FormValidation.Kind.ERROR, navResult.kind);
            assertEquals(Messages.GitLabSCMNavigator_selectedCredentialsMissing(), navResult.getMessage());

            FormValidation srcResult = sourceDescriptor.doCheckCredentialsId(context, serverName, value);
            assertEquals(FormValidation.Kind.ERROR, srcResult.kind);
            assertEquals(Messages.GitLabSCMSource_selectedCredentialsMissing(), srcResult.getMessage());
        }
    }

    private static final class UnsupportedCredentials extends BaseStandardCredentials {
        private static final long serialVersionUID = 1L;

        UnsupportedCredentials(String id) {
            super(CredentialsScope.GLOBAL, id, "Unsupported credential type");
        }
    }
}
