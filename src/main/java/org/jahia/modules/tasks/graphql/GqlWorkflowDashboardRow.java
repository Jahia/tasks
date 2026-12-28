package org.jahia.modules.tasks.graphql;

import graphql.annotations.annotationTypes.GraphQLDescription;
import graphql.annotations.annotationTypes.GraphQLField;
import graphql.annotations.annotationTypes.GraphQLNonNull;
import org.jahia.api.Constants;
import org.jahia.services.content.JCRNodeWrapper;
import org.jahia.services.content.JCRSessionFactory;
import org.jahia.services.content.decorator.JCRUserNode;
import org.jahia.services.usermanager.JahiaUserManagerService;
import org.jahia.services.workflow.Workflow;
import org.jahia.services.workflow.WorkflowVariable;

import javax.jcr.RepositoryException;
import java.util.Locale;

@GraphQLDescription("A running workflow on the Workflows screen")
public class GqlWorkflowDashboardRow {

    private static final String VARIABLE_TITLE = "jcr_title";

    private final WorkflowDashboardRows.Row row;
    private final Locale contentLocale;

    GqlWorkflowDashboardRow(WorkflowDashboardRows.Row row, Locale contentLocale) {
        this.row = row;
        this.contentLocale = contentLocale;
    }

    @GraphQLField
    @GraphQLNonNull
    @GraphQLDescription("Id of the workflow process")
    public String getProcessId() {
        return row.workflow.getId();
    }

    @GraphQLField
    @GraphQLDescription("Name of the workflow, e.g. \"One step publication\", in the viewer's language")
    public String getWorkflowName() {
        Workflow workflow = row.workflow;
        if (workflow.getWorkflowDefinition() != null && workflow.getWorkflowDefinition().getDisplayName() != null) {
            return workflow.getWorkflowDefinition().getDisplayName();
        }
        return workflow.getDisplayName() != null ? workflow.getDisplayName() : workflow.getName();
    }

    @GraphQLField
    @GraphQLDescription("Title the requester gave the workflow, when they gave one")
    public String getTitle() {
        Object title = row.workflow.getVariables() == null ? null : row.workflow.getVariables().get(VARIABLE_TITLE);
        if (title instanceof WorkflowVariable) {
            return ((WorkflowVariable) title).getValue();
        }
        return title == null ? null : title.toString();
    }

    @GraphQLField
    @GraphQLNonNull
    @GraphQLDescription("Path of the node the workflow was started on (the first one the viewer can read)")
    public String getTargetPath() {
        return row.target.path;
    }

    @GraphQLField
    @GraphQLNonNull
    @GraphQLDescription("Identifier of that node")
    public String getTargetId() {
        return row.target.identifier;
    }

    @GraphQLField
    @GraphQLDescription("Key of the site that node belongs to; null outside a site")
    public String getSiteKey() {
        return row.target.siteKey;
    }

    @GraphQLField
    @GraphQLDescription("When the workflow was started, as an ISO-8601 instant")
    public String getStartedAt() {
        return row.workflow.getStartTime() == null ? null : row.workflow.getStartTime().toInstant().toString();
    }

    @GraphQLField
    @GraphQLDescription("Who started the workflow, as a display name")
    public String getStartedBy() {
        String userKey = row.workflow.getStartUser();
        if (userKey == null) {
            return null;
        }
        JCRUserNode user = JahiaUserManagerService.getInstance().lookupUserByPath(userKey);
        return user != null ? user.getDisplayableName() : userKey.substring(userKey.lastIndexOf('/') + 1);
    }

    @GraphQLField
    @GraphQLDescription("Whether the viewer started this workflow")
    public boolean isStartedByMe() {
        return row.startedByMe;
    }

    @GraphQLField
    @GraphQLDescription("Whether the viewer can review this workflow: an open task is assigned to them, or is "
            + "unassigned and lists them among its candidates")
    public boolean isCanReview() {
        return row.myTaskNodeId != null;
    }

    @GraphQLField
    @GraphQLDescription("The task the viewer reviews (see canReview); null when they cannot review")
    public GqlTaskBoard getTask() {
        if (row.myTaskNodeId == null) {
            return null;
        }
        try {
            return new GqlTaskBoard(JCRSessionFactory.getInstance().getCurrentUserSession(Constants.EDIT_WORKSPACE)
                    .getNodeByIdentifier(row.myTaskNodeId));
        } catch (RepositoryException e) {
            return null;
        }
    }

    @GraphQLField
    @GraphQLDescription("Where to look at the content rendered: the node's own URL when it is a page, its "
            + "containing page's otherwise, and null when no page contains it")
    public String getPreviewUrl() {
        try {
            JCRNodeWrapper node = JCRSessionFactory.getInstance()
                    .getCurrentUserSession(Constants.EDIT_WORKSPACE, contentLocale)
                    .getNodeByIdentifier(row.target.identifier);
            return new GqlTaskTarget(node, contentLocale).getPreviewUrl();
        } catch (RepositoryException e) {
            return null;
        }
    }
}
