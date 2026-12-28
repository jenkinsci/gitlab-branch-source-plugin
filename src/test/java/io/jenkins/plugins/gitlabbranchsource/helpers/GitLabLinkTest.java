package io.jenkins.plugins.gitlabbranchsource.helpers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.util.XStream2;
import java.lang.reflect.Field;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class GitLabLinkTest {

    private static final String URL = "https://gitlab.example.com/group/project";

    private static Stream<Arguments> legacyMappings() {
        return Stream.of(
                Arguments.of("gitlab-project", GitLabIcons.ICON_PROJECT, GitLabLink.toProject(URL)),
                Arguments.of("gitlab-branch", GitLabIcons.ICON_BRANCH, GitLabLink.toBranch(URL)),
                Arguments.of("gitlab-logo", GitLabIcons.ICON_GITLAB, GitLabLink.toGroup(URL)),
                Arguments.of("gitlab-commit", GitLabIcons.ICON_COMMIT, GitLabLink.toCommit(URL)),
                Arguments.of("gitlab-mr", GitLabIcons.ICON_MR, GitLabLink.toMergeRequest(URL)),
                Arguments.of("gitlab-tag", GitLabIcons.ICON_TAG, GitLabLink.toTag(URL)));
    }

    @Test
    void factoryMethodsUseJenkinsSymbolIconClassNames() {
        assertFactory(GitLabLink.toGroup(URL), GitLabIcons.ICON_GITLAB, "Group");
        assertFactory(GitLabLink.toProject(URL), GitLabIcons.ICON_PROJECT, "Project");
        assertFactory(GitLabLink.toBranch(URL), GitLabIcons.ICON_BRANCH, "Branch");
        assertFactory(GitLabLink.toMergeRequest(URL), GitLabIcons.ICON_MR, "Merge Request");
        assertFactory(GitLabLink.toTag(URL), GitLabIcons.ICON_TAG, "Tag");
        assertFactory(GitLabLink.toCommit(URL), GitLabIcons.ICON_COMMIT, "Commit");
    }

    private static void assertFactory(GitLabLink link, String expectedIconClassName, String expectedDisplayName) {
        assertEquals(expectedIconClassName, link.getIconClassName());
        assertNull(link.getIconFileName());
        assertEquals(URL, link.getUrl());
        assertEquals(URL, link.getUrlName());
        assertEquals(expectedDisplayName, link.getDisplayName());
    }

    @ParameterizedTest
    @MethodSource("legacyMappings")
    void constructorsMapLegacyIconNamesToSymbols(
            String legacyIconClassName, String expectedSymbol, GitLabLink expectedLink) {
        GitLabLink twoArg = new GitLabLink(legacyIconClassName, URL);
        assertEquals(expectedSymbol, twoArg.getIconClassName());
        assertNull(twoArg.getIconFileName());
        assertEquals(expectedLink, twoArg);
        assertEquals(expectedLink.hashCode(), twoArg.hashCode());

        GitLabLink threeArg = new GitLabLink(legacyIconClassName, URL, expectedLink.getDisplayName());
        assertEquals(expectedSymbol, threeArg.getIconClassName());
        assertNull(threeArg.getIconFileName());
        assertEquals(expectedLink, threeArg);
        assertEquals(expectedLink.hashCode(), threeArg.hashCode());
    }

    @ParameterizedTest
    @MethodSource("legacyMappings")
    void persistedLegacyXmlMigratesToSymbolsOnDeserialization(
            String legacyIconClassName, String expectedSymbol, GitLabLink expectedLink) {
        XStream2 xstream = new XStream2();
        String persistedXml = "<io.jenkins.plugins.gitlabbranchsource.helpers.GitLabLink>"
                + "<iconClassName>"
                + legacyIconClassName
                + "</iconClassName>"
                + "<url>"
                + URL
                + "</url>"
                + "<displayName>"
                + expectedLink.getDisplayName()
                + "</displayName>"
                + "</io.jenkins.plugins.gitlabbranchsource.helpers.GitLabLink>";

        GitLabLink deserialized = (GitLabLink) xstream.fromXML(persistedXml);

        assertEquals(expectedSymbol, deserialized.getIconClassName());
        assertNull(deserialized.getIconFileName());
        assertEquals(URL, deserialized.getUrl());
        assertEquals(expectedLink.getDisplayName(), deserialized.getDisplayName());
        assertEquals(expectedLink, deserialized);
        assertEquals(expectedLink.hashCode(), deserialized.hashCode());

        String reserializedXml = xstream.toXML(deserialized);
        assertTrue(reserializedXml.contains("<iconClassName>" + expectedSymbol + "</iconClassName>"));
        assertFalse(reserializedXml.contains("<iconClassName>" + legacyIconClassName + "</iconClassName>"));
    }

    @ParameterizedTest
    @MethodSource("legacyMappings")
    void getIconClassNameMapsLegacyFieldEvenIfDeserializedWithoutReadResolve(
            String legacyIconClassName, String expectedSymbol, GitLabLink expectedLink) throws Exception {
        GitLabLink link = new GitLabLink("placeholder", URL, expectedLink.getDisplayName());
        Field iconClassNameField = GitLabLink.class.getDeclaredField("iconClassName");
        iconClassNameField.setAccessible(true);
        iconClassNameField.set(link, legacyIconClassName);

        assertEquals(expectedSymbol, link.getIconClassName());
        assertEquals(expectedLink, link);
        assertEquals(expectedLink.hashCode(), link.hashCode());
    }

    @Test
    void customIconClassNamesPassThroughUnchanged() {
        String customIcon = "symbol-star-outline plugin-ionicons-api";
        GitLabLink constructed = new GitLabLink(customIcon, URL, "Custom");
        assertEquals(customIcon, constructed.getIconClassName());
        assertNull(constructed.getIconFileName());

        XStream2 xstream = new XStream2();
        String xml = "<io.jenkins.plugins.gitlabbranchsource.helpers.GitLabLink>"
                + "<iconClassName>"
                + customIcon
                + "</iconClassName>"
                + "<url>"
                + URL
                + "</url>"
                + "<displayName>Custom</displayName>"
                + "</io.jenkins.plugins.gitlabbranchsource.helpers.GitLabLink>";
        GitLabLink deserialized = (GitLabLink) xstream.fromXML(xml);
        assertEquals(customIcon, deserialized.getIconClassName());
        assertEquals(constructed, deserialized);
    }
}
