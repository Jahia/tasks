package org.jahia.modules.tasks.graphql;

import org.jahia.services.workflow.Workflow;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The rules of the Workflows screen: which running workflows a user sees, and which of them they
 * can review. One row per running process, kept when the user can act on one of its open tasks or
 * started it, and can read what it is about.
 *
 * <p>The processes come from the open {@code jnt:workflowTask} nodes, not from
 * {@code WorkflowService#getWorkflowsForUser}: that call returns nothing for the user who started
 * a request on Jahia 8.2.3.0.
 *
 * <p>Every lookup goes through {@link Source}, so these rules run without a repository.
 */
final class WorkflowDashboardRows {

    static final String VARIABLE_NODE_IDS = "nodeIds";
    static final String VARIABLE_NODE_ID = "nodeId";

    private WorkflowDashboardRows() {
    }

    /** An open workflow task node, already resolved to its process. */
    static final class OpenTask {
        final String nodeId;
        final String provider;
        final String processId;
        final String assigneeUserKey;
        final boolean candidate;

        OpenTask(String nodeId, String provider, String processId, String assigneeUserKey, boolean candidate) {
            this.nodeId = nodeId;
            this.provider = provider;
            this.processId = processId;
            this.assigneeUserKey = assigneeUserKey;
            this.candidate = candidate;
        }

        /** Mine when assigned to me, or unassigned and I am among its candidates. */
        boolean actionableBy(String userKey) {
            if (assigneeUserKey == null || assigneeUserKey.isEmpty()) {
                return candidate;
            }
            return assigneeUserKey.equals(userKey);
        }
    }

    /** What a workflow is about, as the user can read it. */
    static final class Target {
        final String identifier;
        final String path;
        final String siteKey;

        Target(String identifier, String path, String siteKey) {
            this.identifier = identifier;
            this.path = path;
            this.siteKey = siteKey;
        }
    }

    /** One row of the screen. */
    static final class Row {
        final Workflow workflow;
        final Target target;
        final boolean startedByMe;
        /** The task node the user reviews, or null when they only started the workflow. */
        final String myTaskNodeId;

        Row(Workflow workflow, Target target, boolean startedByMe, String myTaskNodeId) {
            this.workflow = workflow;
            this.target = target;
            this.startedByMe = startedByMe;
            this.myTaskNodeId = myTaskNodeId;
        }
    }

    interface Source {
        List<OpenTask> openTasks();

        /** The running workflow, or null when the process has ended. */
        Workflow workflow(String provider, String processId);

        /** The node, or null when it does not exist or the user cannot read it. */
        Target readableTarget(String nodeId);
    }

    /**
     * @param userKey the viewer's user key, which is also how the engine records who started a workflow
     * @param siteKey keep only workflows about this site's content; null keeps every site
     */
    static List<Row> forUser(Source source, String userKey, String siteKey) {
        Map<String, List<OpenTask>> byProcess = new LinkedHashMap<>();
        for (OpenTask task : source.openTasks()) {
            if (task.processId != null) {
                byProcess.computeIfAbsent(task.processId, k -> new ArrayList<>()).add(task);
            }
        }

        List<Row> rows = new ArrayList<>();
        for (List<OpenTask> tasks : byProcess.values()) {
            String myTask = tasks.stream().filter(t -> t.actionableBy(userKey)).map(t -> t.nodeId)
                    .findFirst().orElse(null);
            Workflow workflow = source.workflow(tasks.get(0).provider, tasks.get(0).processId);
            if (workflow == null) {
                continue;
            }
            boolean startedByMe = userKey != null && userKey.equals(workflow.getStartUser());
            if (myTask == null && !startedByMe) {
                continue;
            }
            Target target = firstReadableTarget(source, workflow);
            if (target == null || (siteKey != null && !siteKey.equals(target.siteKey))) {
                continue;
            }
            rows.add(new Row(workflow, target, startedByMe, myTask));
        }

        rows.sort(Comparator.comparing((Row r) -> r.workflow.getStartTime(),
                Comparator.nullsLast(Comparator.<Date>reverseOrder())));
        return rows;
    }

    /** The first target the user can read: the request's nodeIds in order, then its single nodeId. */
    static Target firstReadableTarget(Source source, Workflow workflow) {
        Map<String, Object> variables = workflow.getVariables();
        if (variables == null) {
            return null;
        }
        List<String> ids = new ArrayList<>();
        Object many = variables.get(VARIABLE_NODE_IDS);
        if (many instanceof Collection) {
            for (Object id : (Collection<?>) many) {
                if (id != null) {
                    ids.add(id.toString());
                }
            }
        }
        Object one = variables.get(VARIABLE_NODE_ID);
        if (one != null) {
            ids.add(one.toString());
        }
        for (String id : ids) {
            Target target = source.readableTarget(id);
            if (target != null) {
                return target;
            }
        }
        return null;
    }
}
