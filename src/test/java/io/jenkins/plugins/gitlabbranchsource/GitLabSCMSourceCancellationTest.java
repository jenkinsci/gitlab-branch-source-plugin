package io.jenkins.plugins.gitlabbranchsource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.damnhandy.uri.template.UriTemplate;
import hudson.model.TaskListener;
import io.jenkins.plugins.gitlabbranchsource.helpers.GitLabHelper;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import jenkins.scm.api.SCMHead;
import jenkins.scm.api.SCMHeadObserver;
import jenkins.scm.api.SCMRevision;
import jenkins.scm.api.SCMSourceCriteria;
import jenkins.scm.api.SCMSourceOwner;
import jenkins.scm.api.metadata.ObjectMetadataAction;
import org.gitlab4j.api.GitLabApi;
import org.gitlab4j.api.GitLabApiException;
import org.gitlab4j.api.models.Branch;
import org.gitlab4j.api.models.Commit;
import org.gitlab4j.api.models.MergeRequest;
import org.gitlab4j.api.models.Project;
import org.gitlab4j.models.Constants.MergeRequestState;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.mockito.MockedStatic;

@WithJenkins
class GitLabSCMSourceCancellationTest {

    private static JenkinsRule j;

    @BeforeAll
    static void setUp(JenkinsRule rule) {
        j = rule;
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (j != null) {
            j.after();
            j = null;
        }
    }

    @Test
    void cancellationSavesOwnerWhenClientCleanupRestoresInterruption() throws Exception {
        for (boolean heads : new boolean[] {true, false}) {
            GitLabSCMSource source = source();
            Project project = new Project().withId(42L);
            GitLabApi api = api(project);
            CountDownLatch requestStarted = new CountDownLatch(1);
            CountDownLatch releaseRequest = new CountDownLatch(1);
            when(api.getProjectApi().getProject("group/project")).thenAnswer(invocation -> {
                requestStarted.countDown();
                awaitIgnoringInterrupts(releaseRequest);
                return project;
            });
            doAnswer(invocation -> {
                        Thread.currentThread().interrupt();
                        return null;
                    })
                    .when(api)
                    .close();
            SCMSourceOwner owner = source.getOwner();
            doAnswer(invocation -> {
                        assertFalse(
                                Thread.currentThread().isInterrupted(),
                                "Metadata saving must not inherit the cleanup interrupt flag");
                        return null;
                    })
                    .when(owner)
                    .save();
            try (RetrievalRun run = new RetrievalRun(source, api, heads)) {
                try {
                    assertTrue(requestStarted.await(30, TimeUnit.SECONDS));
                    run.caller.interrupt();
                    assertTrue(
                            assertThrows(ExecutionException.class, () -> run.result.get(30, TimeUnit.SECONDS))
                                            .getCause()
                                    instanceof InterruptedException);
                    verify(owner).save();
                    verify(api).close();
                } finally {
                    releaseRequest.countDown();
                }
            }
        }
    }

    @Test
    void cancellationBetweenProjectLookupAndPublicationDoesNotChangeSavedMetadata() throws Exception {
        for (boolean heads : new boolean[] {true, false}) {
            for (boolean timeout : new boolean[] {true, false}) {
                GitLabSCMSource source = source();
                source.setIndexingTimeout(timeout ? 1 : 0);
                Project project = mock(Project.class);
                CountDownLatch snapshotStarted = new CountDownLatch(1);
                CountDownLatch releaseSnapshot = new CountDownLatch(1);
                when(project.getSshUrlToRepo()).thenAnswer(invocation -> {
                    snapshotStarted.countDown();
                    awaitIgnoringInterrupts(releaseSnapshot);
                    return "git@gitlab.example:group/project.git";
                });
                when(project.getHttpUrlToRepo()).thenReturn("https://gitlab.example/group/project.git");
                when(project.getId()).thenReturn(42L);
                GitLabApi api = api(project);
                SCMSourceOwner owner = mock(SCMSourceOwner.class);
                source.setOwner(owner);
                doAnswer(invocation -> {
                            assertNull(source.getProjectId());
                            assertNull(source.getSshRemote());
                            assertNull(source.getHttpRemote());
                            return null;
                        })
                        .when(owner)
                        .save();
                try (RetrievalRun run = new RetrievalRun(source, api, heads)) {
                    assertTrue(snapshotStarted.await(30, TimeUnit.SECONDS));
                    if (!timeout) {
                        run.caller.interrupt();
                    }
                    Throwable failure = assertThrows(
                                    ExecutionException.class, () -> run.result.get(30, TimeUnit.SECONDS))
                            .getCause();
                    assertTrue(timeout ? failure instanceof IOException : failure instanceof InterruptedException);
                    verify(owner).save();
                    releaseSnapshot.countDown();
                    assertTrue(run.worker.awaitTermination(30, TimeUnit.SECONDS));
                    assertNull(source.getProjectId());
                    assertNull(source.getSshRemote());
                    assertNull(source.getHttpRemote());
                    // A cancelled lookup must not populate the cached project either.
                    GitLabApi recoveredApi = api(new Project().withId(84L));
                    assertEquals(
                            Long.valueOf(84L),
                            source.getGitlabProject(recoveredApi).getId());
                } finally {
                    releaseSnapshot.countDown();
                }
            }
        }
    }

    @Test
    void cancelledMergeRequestLoopDoesNotOverwriteMetadataFromNextScan() throws Exception {
        GitLabSCMSource source = source();
        source.setTraits(List.of(new OriginMergeRequestDiscoveryTrait(1)));
        Project project = new Project().withId(42L).withWebUrl("https://gitlab.example/group/project");
        GitLabApi oldApi = api(project);
        List<MergeRequest> oldRequests = List.of(mergeRequest(1L, "first"), mergeRequest(2L, "stale title"));
        when(oldApi.getMergeRequestApi().getMergeRequests(project, MergeRequestState.OPENED))
                .thenReturn(oldRequests);
        CountDownLatch branchStarted = new CountDownLatch(1);
        CountDownLatch releaseBranch = new CountDownLatch(1);
        when(oldApi.getRepositoryApi().getBranch(42L, "main")).thenAnswer(invocation -> {
            branchStarted.countDown();
            awaitIgnoringInterrupts(releaseBranch);
            throw new GitLabApiException("Request failed after cancellation");
        });
        try (RetrievalRun oldRun = new RetrievalRun(source, oldApi, true)) {
            if (!branchStarted.await(5, TimeUnit.SECONDS)) {
                oldRun.result.get(1, TimeUnit.SECONDS);
                throw new AssertionError("Retrieval did not reach the target branch lookup");
            }
            oldRun.caller.interrupt();
            assertTrue(
                    assertThrows(ExecutionException.class, () -> oldRun.result.get(30, TimeUnit.SECONDS))
                                    .getCause()
                            instanceof InterruptedException);

            GitLabApi newApi = api(project);
            List<MergeRequest> newRequests = List.of(mergeRequest(2L, "current title"));
            when(newApi.getMergeRequestApi().getMergeRequests(project, MergeRequestState.OPENED))
                    .thenReturn(newRequests);
            try (RetrievalRun newRun = new RetrievalRun(source, newApi, true)) {
                newRun.result.get(30, TimeUnit.SECONDS);
            }
            releaseBranch.countDown();
            assertTrue(oldRun.worker.awaitTermination(30, TimeUnit.SECONDS));
            MergeRequestSCMHead head =
                    new MergeRequestSCMHead("MR-2", 2, new BranchSCMHead("main"), null, null, null, null, null, null);
            ObjectMetadataAction metadata = source.retrieveActions(head, null, TaskListener.NULL).stream()
                    .filter(ObjectMetadataAction.class::isInstance)
                    .map(ObjectMetadataAction.class::cast)
                    .findFirst()
                    .orElseThrow();
            assertEquals("current title", metadata.getObjectDisplayName());
            verify(oldApi.getRepositoryApi()).getBranch(42L, "main");
        } finally {
            releaseBranch.countDown();
        }
    }

    @Test
    void cancellationClosesObserverAdmissionBeforeInterruptingWorker() throws Exception {
        GitLabSCMSource source = source();
        Project project = new Project().withId(42L).withWebUrl("https://gitlab.example/group/project");
        GitLabApi api = api(project);
        when(api.getRepositoryApi().getBranches(project))
                .thenReturn(List.of(new Branch().withName("main").withCommit(new Commit().withId("abcdef"))));
        CountDownLatch probeStarted = new CountDownLatch(1);
        CountDownLatch releaseProbe = new CountDownLatch(1);
        CountDownLatch workerFinished = new CountDownLatch(1);
        AtomicBoolean observed = new AtomicBoolean();
        AtomicBoolean interrupted = new AtomicBoolean();
        SCMSourceCriteria criteria = (probe, listener) -> {
            probeStarted.countDown();
            try {
                releaseProbe.await();
            } catch (InterruptedException e) {
                // Model a probe that handles interruption and still reports a matching Jenkinsfile.
            }
            return true;
        };
        SCMHeadObserver observer = new SCMHeadObserver() {
            @Override
            public void observe(SCMHead head, SCMRevision revision) {
                observed.set(true);
            }
        };
        ThreadFactory threads = task -> new Thread(task, "cancellation-race-worker") {
            @Override
            public void interrupt() {
                super.interrupt();
                if (probeStarted.getCount() == 0 && interrupted.compareAndSet(false, true)) {
                    try {
                        // Hold Future.cancel inside interrupt until the worker has tried to finish discovery.
                        assertTrue(workerFinished.await(30, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                }
            }
        };
        try (RetrievalRun run = new RetrievalRun(source, api, true, criteria, observer, threads, workerFinished)) {
            try {
                assertTrue(probeStarted.await(30, TimeUnit.SECONDS));
                run.caller.interrupt();
                assertTrue(
                        assertThrows(ExecutionException.class, () -> run.result.get(30, TimeUnit.SECONDS))
                                        .getCause()
                                instanceof InterruptedException);
                assertTrue(interrupted.get());
                assertFalse(observed.get(), "A callback must not start after cancellation interrupts the worker");
            } finally {
                releaseProbe.countDown();
            }
        }
    }

    private static GitLabSCMSource source() {
        GitLabSCMSource source =
                new GitLabSCMSourceBuilder("id", "server", "", "group", "group/project", "project").build();
        source.setOwner(mock(SCMSourceOwner.class));
        source.setTraits(List.of(new BranchDiscoveryTrait(3)));
        return source;
    }

    private static GitLabApi api(Project project) throws Exception {
        GitLabApi api = mock(GitLabApi.class, RETURNS_DEEP_STUBS);
        when(api.getProjectApi().getProject("group/project")).thenReturn(project);
        Branch branch = new Branch().withName("main").withCommit(new Commit().withId("abcdef"));
        when(api.getRepositoryApi().getBranch(42L, "main")).thenReturn(branch);
        return api;
    }

    private static MergeRequest mergeRequest(long iid, String title) {
        MergeRequest mr = mock(MergeRequest.class, RETURNS_DEEP_STUBS);
        when(mr.getIid()).thenReturn(iid);
        when(mr.getSourceProjectId()).thenReturn(42L);
        when(mr.getTargetProjectId()).thenReturn(42L);
        when(mr.getSourceBranch()).thenReturn("feature-" + iid);
        when(mr.getTargetBranch()).thenReturn("main");
        when(mr.getTitle()).thenReturn(title);
        when(mr.getSha()).thenReturn("abcdef");
        return mr;
    }

    private static void awaitIgnoringInterrupts(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                latch.await();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Runs real worker threads with a mocked API, including a request that ignores interruption. */
    private static class RetrievalRun implements AutoCloseable {
        private final ExecutorService worker;
        private final FutureTask<Void> result;
        private final Thread caller;

        private RetrievalRun(GitLabSCMSource source, GitLabApi api, boolean heads) {
            this(source, api, heads, null, SCMHeadObserver.collect(), Executors.defaultThreadFactory(), null);
        }

        private RetrievalRun(
                GitLabSCMSource source,
                GitLabApi api,
                boolean heads,
                SCMSourceCriteria criteria,
                SCMHeadObserver observer,
                ThreadFactory threads,
                CountDownLatch finished) {
            worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), threads) {
                @Override
                protected <T> RunnableFuture<T> newTaskFor(Callable<T> task) {
                    return super.newTaskFor(() -> {
                        try {
                            return task.call();
                        } finally {
                            if (finished != null) {
                                finished.countDown();
                            }
                        }
                    });
                }

                @Override
                public void execute(Runnable command) {
                    super.execute(() -> {
                        try (MockedStatic<GitLabHelper> helper = mockStatic(GitLabHelper.class)) {
                            helper.when(() -> GitLabHelper.apiBuilder(source.getOwner(), "server", ""))
                                    .thenReturn(api);
                            helper.when(() -> GitLabHelper.mergeRequestUriTemplate(anyString()))
                                    .thenAnswer(invocation -> UriTemplate.buildFromTemplate(
                                                    invocation.<String>getArgument(0))
                                            .template("/-/merge_requests/{iid}")
                                            .build());
                            helper.when(() -> GitLabHelper.branchUriTemplate(anyString()))
                                    .thenAnswer(invocation -> UriTemplate.buildFromTemplate(
                                                    invocation.<String>getArgument(0))
                                            .template("/-/tree/{branch}")
                                            .build());
                            command.run();
                        }
                    });
                }
            };
            result = new FutureTask<>(() -> {
                try (MockedStatic<Executors> executors = mockStatic(Executors.class)) {
                    executors.when(Executors::newSingleThreadExecutor).thenReturn(worker);
                    if (heads) {
                        source.retrieve(criteria, observer, null, TaskListener.NULL);
                    } else {
                        source.retrieve(new BranchSCMHead("main"), TaskListener.NULL);
                    }
                }
                return null;
            });
            caller = new Thread(result, "retrieval-caller");
            caller.start();
        }

        @Override
        public void close() throws Exception {
            caller.interrupt();
            caller.join(TimeUnit.SECONDS.toMillis(30));
            worker.shutdownNow();
        }
    }
}
