package io.jenkins.plugins.gitlabbranchsource;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

import hudson.model.Item;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.security.AccessControlled;
import hudson.util.FormValidation;
import io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper;
import jenkins.model.Jenkins;
import org.gitlab4j.api.GitLabApi;
import org.gitlab4j.api.GitLabApiException;
import org.gitlab4j.api.GroupApi;
import org.gitlab4j.api.models.Group;
import org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.Issue;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

@WithJenkins
class GitLabSCMNavigatorTest {

    private static final String LOW_PRIV_USER = "lowpriv";
    private static final String AUTHORIZED_USER = "authorized";
    private static final String SERVER = "server";
    private static final String GROUP_NAME = "acme-group";
    private static final String CREDENTIALS_ID = "some-pat";

    private static JenkinsRule j;

    private MockedStatic<GitLabHelper> utilities;

    @BeforeAll
    static void setUp(JenkinsRule rule) {
        j = rule;
    }

    @AfterAll
    static void tearDownJenkins() throws Exception {
        if (j != null) {
            j.after();
            j = null;
        }
    }

    @BeforeEach
    void setUp() {
        utilities = Mockito.mockStatic(GitLabHelper.class);
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(
                new MockAuthorizationStrategy().grant(Jenkins.READ).everywhere().to(LOW_PRIV_USER, AUTHORIZED_USER));
    }

    @AfterEach
    void tearDown() {
        utilities.close();
    }

    @Issue("SECURITY-3954")
    @Test
    void doCheckProjectOwnerDeniesUserWithoutManagePermissionWhenNoItemContext() {
        stubApiBuilderWithGroup();

        FormValidation actual;
        try (ACLContext ignored = ACL.as(User.getOrCreateByIdOrFullName(LOW_PRIV_USER))) {
            actual = GitLabSCMNavigator.DescriptorImpl.doCheckProjectOwner(null, CREDENTIALS_ID, GROUP_NAME, SERVER);
        }

        utilities.verify(() -> GitLabHelper.apiBuilder(any(), anyString(), anyString()), Mockito.never());
        assertNull(actual.getMessage());
    }

    @Issue("SECURITY-3954")
    @Test
    void doCheckProjectOwnerDeniesUserWithOnlyItemReadOnTheJob() throws Exception {
        stubApiBuilderWithGroup();
        ((MockAuthorizationStrategy) j.jenkins.getAuthorizationStrategy())
                .grant(Item.READ)
                .everywhere()
                .to(LOW_PRIV_USER);
        WorkflowMultiBranchProject job = j.createProject(WorkflowMultiBranchProject.class);

        FormValidation actual;
        try (ACLContext ignored = ACL.as(User.getOrCreateByIdOrFullName(LOW_PRIV_USER))) {
            actual = GitLabSCMNavigator.DescriptorImpl.doCheckProjectOwner(job, CREDENTIALS_ID, GROUP_NAME, SERVER);
        }

        utilities.verify(
                () -> GitLabHelper.apiBuilder(any(AccessControlled.class), anyString(), anyString()), Mockito.never());
        assertNull(actual.getMessage());
    }

    @Test
    void doCheckProjectOwnerAllowsUserWithCredentialsViewPermission() throws Exception {
        stubApiBuilderWithGroup();
        ((MockAuthorizationStrategy) j.jenkins.getAuthorizationStrategy())
                .grant(Item.READ, Item.EXTENDED_READ)
                .everywhere()
                .to(AUTHORIZED_USER);
        WorkflowMultiBranchProject job = j.createProject(WorkflowMultiBranchProject.class);

        FormValidation actual;
        try (ACLContext ignored = ACL.as(User.getOrCreateByIdOrFullName(AUTHORIZED_USER))) {
            actual = GitLabSCMNavigator.DescriptorImpl.doCheckProjectOwner(job, CREDENTIALS_ID, GROUP_NAME, SERVER);
        }

        utilities.verify(
                () -> GitLabHelper.apiBuilder(any(AccessControlled.class), anyString(), anyString()), Mockito.times(1));
        assertTrue(actual.getMessage().contains(GROUP_NAME));
    }

    private void stubApiBuilderWithGroup() {
        Group group = new Group();
        group.setName(GROUP_NAME);
        group.setFullName(GROUP_NAME);
        GroupApi groupApi = Mockito.mock(GroupApi.class);
        try {
            Mockito.when(groupApi.getGroup(GROUP_NAME)).thenReturn(group);
        } catch (GitLabApiException e) {
            throw new AssertionError(e);
        }
        GitLabApi gitLabApi = Mockito.mock(GitLabApi.class);
        Mockito.when(gitLabApi.getGroupApi()).thenReturn(groupApi);
        utilities
                .when(() -> GitLabHelper.apiBuilder(any(), anyString(), anyString()))
                .thenReturn(gitLabApi);
    }
}
