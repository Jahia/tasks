package org.jahia.modules.tasks.graphql;

import org.jahia.services.workflow.Workflow;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkflowDashboardRowsTest {

    private static final String ROBIN = "/users/ei/ij/jj/robin";
    private static final String PAM = "/users/jb/ac/eh/pam";
    private static final String PENNY = "/users/hj/di/ac/penny";

    private final FakeSource source = new FakeSource();

    @Test
    void candidateSeesTheWorkflowAndCanReviewIt() {
        source.workflow("6", PAM, 1000, "page-a");
        source.task("task-6", "6", null, true);
        source.target("page-a", "/sites/luxe/home/a", "luxe");

        List<WorkflowDashboardRows.Row> rows = WorkflowDashboardRows.forUser(source, ROBIN, null);

        assertEquals(1, rows.size());
        assertEquals("task-6", rows.get(0).myTaskNodeId);
        assertFalse(rows.get(0).startedByMe);
        assertEquals("/sites/luxe/home/a", rows.get(0).target.path);
    }

    @Test
    void requesterSeesTheWorkflowTheyStartedWithoutReviewingIt() {
        source.workflow("6", PAM, 1000, "page-a");
        source.task("task-6", "6", null, false);
        source.target("page-a", "/sites/luxe/home/a", "luxe");

        List<WorkflowDashboardRows.Row> rows = WorkflowDashboardRows.forUser(source, PAM, null);

        assertEquals(1, rows.size());
        assertTrue(rows.get(0).startedByMe);
        assertNull(rows.get(0).myTaskNodeId);
    }

    @Test
    void someoneElsesWorkflowIsHidden() {
        source.workflow("7", PENNY, 1000, "page-a");
        source.task("task-7", "7", null, false);
        source.target("page-a", "/sites/luxe/home/a", "luxe");

        assertTrue(WorkflowDashboardRows.forUser(source, PAM, null).isEmpty());
    }

    @Test
    void aTaskAnotherUserTookIsNotMineToReview() {
        source.workflow("6", PAM, 1000, "page-a");
        source.task("task-6", "6", PENNY, true);
        source.target("page-a", "/sites/luxe/home/a", "luxe");

        assertTrue(WorkflowDashboardRows.forUser(source, ROBIN, null).isEmpty());
    }

    @Test
    void aTaskAssignedToMeIsMineEvenWhenIAmNoCandidate() {
        source.workflow("6", PAM, 1000, "page-a");
        source.task("task-6", "6", ROBIN, false);
        source.target("page-a", "/sites/luxe/home/a", "luxe");

        assertEquals("task-6", WorkflowDashboardRows.forUser(source, ROBIN, null).get(0).myTaskNodeId);
    }

    @Test
    void unreadableContentDropsTheRow() {
        source.workflow("6", PAM, 1000, "page-a");
        source.task("task-6", "6", null, true);

        assertTrue(WorkflowDashboardRows.forUser(source, ROBIN, null).isEmpty());
    }

    @Test
    void theFirstReadableNodeOfTheRequestIsTheTarget() {
        source.workflow("6", PAM, 1000, "hidden", "page-b");
        source.task("task-6", "6", null, true);
        source.target("page-b", "/sites/luxe/home/b", "luxe");

        assertEquals("/sites/luxe/home/b", WorkflowDashboardRows.forUser(source, ROBIN, null).get(0).target.path);
    }

    @Test
    void theSiteFilterKeepsOnlyThatSitesWorkflows() {
        source.workflow("6", PAM, 1000, "page-a");
        source.task("task-6", "6", null, true);
        source.target("page-a", "/sites/luxe/home/a", "luxe");
        source.workflow("8", PAM, 2000, "page-c");
        source.task("task-8", "8", null, true);
        source.target("page-c", "/sites/digitall/home/c", "digitall");

        List<WorkflowDashboardRows.Row> luxe = WorkflowDashboardRows.forUser(source, ROBIN, "luxe");

        assertEquals(1, luxe.size());
        assertEquals("luxe", luxe.get(0).target.siteKey);
        assertEquals(2, WorkflowDashboardRows.forUser(source, ROBIN, null).size());
    }

    @Test
    void oneRowPerWorkflowNewestFirst() {
        source.workflow("6", PAM, 1000, "page-a");
        source.task("task-6a", "6", null, false);
        source.task("task-6b", "6", null, true);
        source.target("page-a", "/sites/luxe/home/a", "luxe");
        source.workflow("7", PENNY, 5000, "page-b");
        source.task("task-7", "7", null, true);
        source.target("page-b", "/sites/luxe/home/b", "luxe");

        List<WorkflowDashboardRows.Row> rows = WorkflowDashboardRows.forUser(source, ROBIN, null);

        assertEquals(Arrays.asList("7", "6"), Arrays.asList(rows.get(0).workflow.getId(), rows.get(1).workflow.getId()));
        assertEquals("task-6b", rows.get(1).myTaskNodeId);
    }

    @Test
    void anEndedProcessIsSkipped() {
        source.task("task-9", "9", null, true);

        assertTrue(WorkflowDashboardRows.forUser(source, ROBIN, null).isEmpty());
    }

    private static final class FakeSource implements WorkflowDashboardRows.Source {
        private final List<WorkflowDashboardRows.OpenTask> tasks = new ArrayList<>();
        private final Map<String, Workflow> workflows = new HashMap<>();
        private final Map<String, WorkflowDashboardRows.Target> targets = new HashMap<>();

        void task(String nodeId, String processId, String assignee, boolean candidate) {
            tasks.add(new WorkflowDashboardRows.OpenTask(nodeId, "jBPM", processId, assignee, candidate));
        }

        void workflow(String processId, String startUser, long startTime, String... nodeIds) {
            Workflow workflow = new Workflow("1-step-publication", processId, "jBPM");
            workflow.setStartUser(startUser);
            workflow.setStartTime(new Date(startTime));
            Map<String, Object> variables = new HashMap<>();
            variables.put(WorkflowDashboardRows.VARIABLE_NODE_IDS, Arrays.asList(nodeIds));
            workflow.setVariables(variables);
            workflows.put(processId, workflow);
        }

        void target(String id, String path, String siteKey) {
            targets.put(id, new WorkflowDashboardRows.Target(id, path, siteKey));
        }

        @Override
        public List<WorkflowDashboardRows.OpenTask> openTasks() {
            return Collections.unmodifiableList(tasks);
        }

        @Override
        public Workflow workflow(String provider, String processId) {
            return workflows.get(processId);
        }

        @Override
        public WorkflowDashboardRows.Target readableTarget(String nodeId) {
            return targets.get(nodeId);
        }
    }
}
