package io.jenkins.plugins.gitlabbranchsource.helpers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import hudson.plugins.git.GitChangeSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class GitLabBrowserTest {

    private static final String COMMIT = "5b0e9d9a54ec0f2b6a8ec9f0d3a1f6c2b9a1d7e4";
    private static final String COMMIT_URL = "https://gitlab.example.com/group/project/commit/" + COMMIT;

    private final GitLabBrowser browser = new GitLabBrowser("https://gitlab.example.com/group/project");

    @Test
    void diffLinksPointAtTheFile() throws Exception {
        Map<String, GitChangeSet.Path> paths = new GitChangeSet(
                        List.of(
                                "commit " + COMMIT,
                                "tree 9d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8a9b0c1d2e",
                                "parent 1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b",
                                "author Jane Doe <jane@example.com> 1764666000 +0000",
                                "committer Jane Doe <jane@example.com> 1764666000 +0000",
                                "",
                                "    Update the readme and drop an old page",
                                "",
                                ":100644 100644 1111111111111111111111111111111111111111 "
                                        + "2222222222222222222222222222222222222222 M\tREADME.md",
                                ":100644 000000 3333333333333333333333333333333333333333 "
                                        + "0000000000000000000000000000000000000000 D\tdocs/old.md"),
                        false)
                .getPaths().stream().collect(Collectors.toMap(GitChangeSet.Path::getPath, Function.identity()));

        // GitLab anchors each file of a commit page by the SHA-1 of its path
        assertEquals(
                COMMIT_URL + "#8ec9a00bfd09b3190ac6b22251dbb1aa95a0579d",
                browser.getDiffLink(paths.get("README.md")).toString());
        // a deleted file has no page of its own, so its file link is the diff
        assertEquals(
                COMMIT_URL + "#b34af7e43d39a2ba6c1b352151e6401785061bf2",
                browser.getFileLink(paths.get("docs/old.md")).toString());
    }
}
