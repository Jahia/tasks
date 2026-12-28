package org.jahia.modules.tasks.graphql;

import graphql.annotations.annotationTypes.GraphQLDescription;
import graphql.annotations.annotationTypes.GraphQLField;
import graphql.annotations.annotationTypes.GraphQLName;
import graphql.annotations.annotationTypes.GraphQLNonNull;
import graphql.annotations.annotationTypes.GraphQLTypeExtension;
import org.jahia.api.Constants;
import org.jahia.modules.graphql.provider.dxm.DXGraphQLProvider;
import org.jahia.services.content.JCRCallback;
import org.jahia.services.content.JCRNodeIteratorWrapper;
import org.jahia.services.content.JCRNodeWrapper;
import org.jahia.services.content.JCRSessionFactory;
import org.jahia.services.content.JCRSessionWrapper;
import org.jahia.services.content.decorator.JCRSiteNode;
import org.jahia.services.content.JCRTemplate;
import org.jahia.services.usermanager.JahiaUser;
import org.jahia.services.workflow.Workflow;
import org.jahia.services.workflow.WorkflowService;
import org.jahia.services.workflow.WorkflowTask;
import org.jahia.utils.LanguageCodeConverters;
import org.jahia.utils.i18n.JahiaLocaleContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.jcr.ItemNotFoundException;
import javax.jcr.RepositoryException;
import javax.jcr.query.Query;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Root {@code workflowDashboard} query, behind the Workflows screen that replaces jContent's GWT
 * workflow dashboard. The rules live in {@link WorkflowDashboardRows}; this class feeds them from
 * the repository and the workflow engine.
 */
@GraphQLTypeExtension(DXGraphQLProvider.Query.class)
public final class WorkflowDashboardQueryExtensions {

    private static final Logger logger = LoggerFactory.getLogger(WorkflowDashboardQueryExtensions.class);

    private static final String OPEN_WORKFLOW_TASKS =
            "select * from [jnt:workflowTask] as task where task.state is null or task.state <> 'finished'";

    private WorkflowDashboardQueryExtensions() {
    }

    @GraphQLField
    @GraphQLNonNull
    @GraphQLDescription("Running workflows the caller can review or started, newest first, about content they can "
            + "read. One row per workflow")
    public static List<GqlWorkflowDashboardRow> workflowDashboard(
            @GraphQLName("siteKey") @GraphQLDescription("Keep only workflows about this site's content; omit for every site")
            String siteKey,
            @GraphQLName("language") @GraphQLDescription("Language to preview the content in; the caller's own when omitted")
            String language) throws RepositoryException {
        JCRSessionWrapper session = JCRSessionFactory.getInstance().getCurrentUserSession(Constants.EDIT_WORKSPACE);
        JahiaUser user = TaskAuthorizationService.requireNonGuest(session);
        Locale contentLocale = language == null || language.isEmpty()
                ? JahiaLocaleContextHolder.getLocale() : LanguageCodeConverters.languageCodeToLocale(language);

        List<WorkflowDashboardRows.Row> rows = WorkflowDashboardRows.forUser(
                new RepositorySource(user, JahiaLocaleContextHolder.getLocale()), user.getUserKey(), siteKey);
        return rows.stream().map(row -> new GqlWorkflowDashboardRow(row, contentLocale)).collect(Collectors.toList());
    }

    /** The open workflow tasks and their workflows, read from the repository and the engine. */
    private static final class RepositorySource implements WorkflowDashboardRows.Source {

        private final JahiaUser user;
        private final Locale uiLocale;
        private final WorkflowService workflowService = WorkflowService.getInstance();
        private final Map<String, Workflow> workflows = new HashMap<>();

        RepositorySource(JahiaUser user, Locale uiLocale) {
            this.user = user;
            this.uiLocale = uiLocale;
        }

        /**
         * Read with a system session: task nodes sit in each requester's user space. Only the
         * candidate flag and the process id leave this method; the rows are scoped by
         * {@link WorkflowDashboardRows}.
         */
        @Override
        public List<WorkflowDashboardRows.OpenTask> openTasks() {
            Set<String> candidateIds = TaskAuthorizationService.get().getCandidateIdentifiers(user);
            try {
                return JCRTemplate.getInstance().doExecuteWithSystemSession((JCRCallback<List<WorkflowDashboardRows.OpenTask>>) system -> {
                    List<WorkflowDashboardRows.OpenTask> tasks = new ArrayList<>();
                    JCRNodeIteratorWrapper nodes = system.getWorkspace().getQueryManager()
                            .createQuery(OPEN_WORKFLOW_TASKS, Query.JCR_SQL2).execute().getNodes();
                    while (nodes.hasNext()) {
                        JCRNodeWrapper node = (JCRNodeWrapper) nodes.nextNode();
                        WorkflowDashboardRows.OpenTask task = toOpenTask(node, candidateIds);
                        if (task != null) {
                            tasks.add(task);
                        }
                    }
                    return tasks;
                });
            } catch (RepositoryException e) {
                throw new TaskGraphQLException("Unable to list the running workflows", e);
            }
        }

        private WorkflowDashboardRows.OpenTask toOpenTask(JCRNodeWrapper node, Set<String> candidateIds) throws RepositoryException {
            String provider = node.getPropertyAsString("provider");
            String taskId = node.getPropertyAsString("taskId");
            if (provider == null || taskId == null) {
                return null;
            }
            WorkflowTask engineTask;
            try {
                engineTask = workflowService.getWorkflowTask(taskId, provider, uiLocale);
            } catch (RuntimeException e) {
                // A task node can outlive its engine task; it simply has no running process to list.
                logger.debug("No engine task {} for {}", taskId, node.getPath(), e);
                return null;
            }
            if (engineTask == null || engineTask.getProcessId() == null) {
                return null;
            }
            return new WorkflowDashboardRows.OpenTask(node.getIdentifier(), provider, engineTask.getProcessId(),
                    node.getPropertyAsString("assigneeUserKey"),
                    TaskAuthorizationService.get().isCandidate(node, candidateIds));
        }

        @Override
        public Workflow workflow(String provider, String processId) {
            return workflows.computeIfAbsent(provider + "/" + processId, k -> {
                try {
                    return workflowService.getWorkflow(provider, processId, uiLocale);
                } catch (RuntimeException e) {
                    logger.debug("No running workflow {} on {}", processId, provider, e);
                    return null;
                }
            });
        }

        /** Through the caller's own session, so an unreadable node drops the row. */
        @Override
        public WorkflowDashboardRows.Target readableTarget(String nodeId) {
            try {
                JCRNodeWrapper node = JCRSessionFactory.getInstance().getCurrentUserSession(Constants.EDIT_WORKSPACE)
                        .getNodeByIdentifier(nodeId);
                JCRSiteNode site = node.getResolveSite();
                return new WorkflowDashboardRows.Target(node.getIdentifier(), node.getPath(),
                        site != null ? site.getSiteKey() : null);
            } catch (ItemNotFoundException e) {
                return null;
            } catch (RepositoryException e) {
                logger.debug("Cannot read workflow target {}", nodeId, e);
                return null;
            }
        }
    }
}
