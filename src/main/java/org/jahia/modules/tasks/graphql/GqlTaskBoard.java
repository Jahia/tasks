package org.jahia.modules.tasks.graphql;

import graphql.annotations.annotationTypes.GraphQLDescription;
import graphql.annotations.annotationTypes.GraphQLField;
import graphql.annotations.annotationTypes.GraphQLName;
import graphql.annotations.annotationTypes.GraphQLNonNull;
import org.jahia.api.Constants;
import org.jahia.modules.graphql.provider.dxm.node.GqlJcrNode;
import org.jahia.modules.graphql.provider.dxm.node.GqlJcrNodeImpl;
import org.jahia.services.content.JCRNodeWrapper;
import org.jahia.services.content.JCRSessionFactory;
import org.jahia.services.content.JCRSessionWrapper;
import org.jahia.services.usermanager.JahiaUser;
import org.jahia.services.usermanager.JahiaUserManagerService;
import org.jahia.services.workflow.Workflow;
import org.jahia.services.workflow.WorkflowService;
import org.jahia.services.workflow.WorkflowTask;
import org.jahia.utils.i18n.JahiaLocaleContextHolder;
import org.jahia.utils.i18n.Messages;

import javax.jcr.ItemNotFoundException;
import javax.jcr.PathNotFoundException;
import javax.jcr.RepositoryException;
import javax.jcr.Value;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One row of the task board GraphQL query -- wraps a {@code jnt:task} or
 * {@code jnt:workflowTask} node. Checked JCR exceptions are caught and rethrown
 * unchecked so this type stays usable as a plain stream-mapping target.
 */
@GraphQLDescription("A row of the task board: a jnt:task or jnt:workflowTask node")
public class GqlTaskBoard {

    // Deliberately narrower than core's Messages#RB_MACRO: that pattern is only ever matched
    // with Matcher#matches() (whole-input), so it can't be reused as-is against our titles,
    // which embed the macro followed by literal text (see getTitle()'s javadoc below).
    private static final Pattern RESOURCE_BUNDLE_MACRO = Pattern.compile("##resourceBundle\\([^\"#]*\\)##");

    // viewerRole values -- a small closed vocabulary rather than a real GraphQL enum, so adding a
    // role later doesn't break clients that switch on the string.
    private static final String ROLE_ASSIGNEE = "assignee";
    private static final String ROLE_CANDIDATE = "candidate";
    private static final String ROLE_NONE = "none";

    // The single child node jnt:task declares (see definitions.cnd) -- the workflow-specific form
    // data attached to a task, e.g. a jnt:simpleWorkflow.
    private static final String TASK_DATA_NODE = "taskData";

    // Namespace for the candidate "displayable name" entries in the per-request display-name memo,
    // which the account-name lookups share -- see resolveCandidateDisplayName().
    private static final String DISPLAYABLE_NAME_MEMO_PREFIX = "displayable:";

    // The one terminal state this board recognises, mirroring TaskBoardQueryExtensions' own
    // constant -- declared again rather than shared, so neither class reaches into the other for
    // a three-character string.
    private static final String CLOSED_STATE = "finished";

    private final JCRNodeWrapper node;

    // Everything this row shares with the other rows of the same request: the viewer's expanded
    // candidate identifiers (user key/path + group memberships), the userKey -> display name memo
    // and the workflow-process memo. Supplied by TaskBoardQueryExtensions#taskBoard, which builds
    // one per request; a row built outside that path (single-task query, mutation result) gets a
    // context of its own, so the caches still apply within that one row and no branch here has to
    // care whether it has a context at all.
    private final TaskBoardRequestContext context;

    // What the engine still knows about this row -- see liveWorkflow(). volatile because
    // graphql-java may resolve workflowSummary and requestItems of the same row on different
    // threads: resolving twice is wasteful but harmless, publishing a half-built holder is not.
    private volatile LiveWorkflow liveWorkflow;

    public GqlTaskBoard(JCRNodeWrapper node) {
        this(node, new TaskBoardRequestContext(null));
    }

    GqlTaskBoard(JCRNodeWrapper node, TaskBoardRequestContext context) {
        this.node = node;
        this.context = context;
    }

    private Set<String> candidateIdentifiers(JahiaUser user) {
        return context.getCandidateIdentifiers(user);
    }

    @GraphQLField
    @GraphQLNonNull
    @GraphQLDescription("Task node identifier")
    public String getId() {
        try {
            return node.getIdentifier();
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to read task identifier", e);
        }
    }

    @GraphQLField
    @GraphQLDescription("Task title")
    public String getTitle() {
        // Workflow-created tasks store jcr:title as a "##resourceBundle##" macro -- taking a
        // resource key and a bundle name as its two arguments -- followed by literal text of the
        // form " : <page name>" (see core's JBPMTaskLifeCycleEventListener -- the key is the
        // workflow step, e.g. "review"; the suffix after the macro is the target content's display
        // name, appended as literal text, not part of the macro itself). Core's own
        // Messages#interpolateResourceBundleMacro only resolves a macro that is the ENTIRE input
        // (it matches with Matcher#matches()), so it can't be called on this title directly -- it
        // would just return it unchanged, macro and all. This extracts just the resource-bundle
        // macro substring, resolves that through the same core utility, and splices the result
        // back into the surrounding literal text. Plain jnt:task titles (no macro at all) pass
        // through unchanged.
        String title = node.getPropertyAsString("jcr:title");
        if (title == null) {
            return null;
        }
        Matcher matcher = RESOURCE_BUNDLE_MACRO.matcher(title);
        if (!matcher.find()) {
            return title;
        }
        try {
            JCRSessionWrapper session = JCRSessionFactory.getInstance().getCurrentUserSession(Constants.EDIT_WORKSPACE);
            Locale locale = session.getLocale() != null ? session.getLocale() : JahiaLocaleContextHolder.getLocale();
            String resolvedMacro = Messages.interpolateResourceBundleMacro(matcher.group(), locale, null);
            return title.substring(0, matcher.start()) + resolvedMacro + title.substring(matcher.end());
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to resolve task title", e);
        }
    }

    @GraphQLField
    @GraphQLDescription("Username of the task creator")
    public String getCreator() {
        return node.getPropertyAsString("jcr:createdBy");
    }

    @GraphQLField
    @GraphQLDescription("User key of the current task owner (assignee)")
    public String getOwner() {
        return node.getPropertyAsString("assigneeUserKey");
    }

    @GraphQLField
    @GraphQLDescription("Task state: active, started, finished or suspended")
    public String getState() {
        return node.getPropertyAsString("state");
    }

    @GraphQLField
    @GraphQLDescription("The underlying node type: jnt:task or jnt:workflowTask")
    public String getTaskType() {
        try {
            return node.getPrimaryNodeTypeName();
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to read task node type", e);
        }
    }

    @GraphQLField
    @GraphQLDescription("Due date, as stored on the task node")
    public String getDueDate() {
        return node.getPropertyAsString("dueDate");
    }

    @GraphQLField
    @GraphQLDescription("Outcomes this task can be completed with (workflow-specific; empty when none are declared)")
    public List<String> getPossibleOutcomes() {
        return readPossibleOutcomes(node);
    }

    @GraphQLField
    @GraphQLDescription("Task description")
    public String getDescription() {
        return node.getPropertyAsString("description");
    }

    @GraphQLField
    @GraphQLDescription("Task priority: low, normal or high")
    public String getPriority() {
        return node.getPropertyAsString("priority");
    }

    @GraphQLField
    @GraphQLDescription("Display name of the current assignee, resolved from assigneeUserKey; null if unassigned "
            + "or the key doesn't resolve to a readable user node")
    public String getAssigneeDisplayName() {
        String assigneeUserKey = node.getPropertyAsString("assigneeUserKey");
        if (assigneeUserKey == null || assigneeUserKey.isEmpty()) {
            return null;
        }
        try {
            return resolveUserDisplayName(assigneeUserKey);
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to resolve assignee display name", e);
        }
    }

    // Shared by getAssigneeDisplayName() and getWorkflowSummary()'s start-user resolution -- both
    // are "a stored user key that should resolve to the account's own name". Candidates take the
    // friendlier route instead (see lookUpDisplayableName below).
    //
    // Memoized per request (#64): the same assignee, the same candidate group and the same
    // workflow start user recur across the rows of a page, and each miss is a JCR node lookup.
    // The memo lives on the request context, never in a static field -- what a userKey resolves
    // to (or whether it resolves at all) is a function of the caller's own session.
    private String resolveUserDisplayName(String userKey) throws RepositoryException {
        return context.displayName(userKey, GqlTaskBoard::lookUpUserDisplayName);
    }

    private static String lookUpUserDisplayName(String userKey) throws RepositoryException {
        try {
            return JCRSessionFactory.getInstance().getCurrentUserSession(Constants.EDIT_WORKSPACE)
                    .getNode(userKey).getName();
        } catch (PathNotFoundException e) {
            // Not a resolvable node path on this provider/version -- fall back to the raw key
            // rather than erroring, since legacy data may store it in a different format.
            return userKey;
        }
    }

    /**
     * The label to show for one {@code candidates} value (#60): the principal's own DISPLAYABLE
     * name rather than its node name -- {@link JCRNodeWrapper#getDisplayableName()}, which returns
     * the node's {@code jcr:title} when one is set and the node name when it isn't. A group titled
     * "Task testers (trial)" reads as that instead of as "task-testers"; one with no title set
     * (e.g. /sites/&lt;site&gt;/groups/site-administrators on a stock site, verified on the bench)
     * is unchanged, since the fallback IS the node name. Same for user nodes.
     *
     * <p>Deliberately not routed through {@link #lookUpUserDisplayName} even though both take a
     * JCR principal path: the Owner column and the workflow summary name an ACCOUNT ("root"), and
     * are matched against by the board's search/sort (see TaskBoardQueryExtensions), where an
     * editable title is the wrong thing to key on.
     *
     * <p>Memoized on the same per-request map, under a prefixed key: the two lookups answer
     * different questions about the SAME paths (a user can be both this task's assignee and
     * another's candidate), so sharing one key would let whichever field resolved first decide
     * what the other one shows.
     */
    private String resolveCandidateDisplayName(String principalPath) throws RepositoryException {
        // The resolver reads the captured path, not the memo key it is handed -- the key carries
        // the namespace prefix, the lookup must not.
        return context.displayName(DISPLAYABLE_NAME_MEMO_PREFIX + principalPath,
                memoKey -> lookUpDisplayableName(principalPath));
    }

    private static String lookUpDisplayableName(String principalPath) throws RepositoryException {
        try {
            return JCRSessionFactory.getInstance().getCurrentUserSession(Constants.EDIT_WORKSPACE)
                    .getNode(principalPath).getDisplayableName();
        } catch (PathNotFoundException e) {
            // Same resilience as lookUpUserDisplayName: a value that doesn't resolve to a node
            // this viewer can read is shown verbatim rather than failing the whole row.
            return principalPath;
        }
    }

    @GraphQLField
    @GraphQLDescription("When the task was closed, as an ISO-8601 instant, or null if it is not closed. "
            + "Normally the closedDate stamped by the mutation that finished it; for a task closed before "
            + "that property existed, jcr:lastModified stands in -- the last thing to happen to a closed "
            + "task is, in practice, its closing.")
    public String getClosedDate() {
        try {
            if (!CLOSED_STATE.equals(node.getPropertyAsString("state"))) {
                return null;
            }

            String property = node.hasProperty("closedDate") ? "closedDate" : "jcr:lastModified";
            if (!node.hasProperty(property)) {
                return null;
            }

            return node.getProperty(property).getDate().toInstant().toString();
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to read task closing date", e);
        }
    }

    @GraphQLField
    @GraphQLDescription("Task creation date/time (jcr:created), as an ISO-8601 instant; null if unavailable")
    public String getCreatedDate() {
        try {
            if (!node.hasProperty("jcr:created")) {
                return null;
            }
            return node.getProperty("jcr:created").getDate().toInstant().toString();
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to read task creation date", e);
        }
    }

    @GraphQLField
    @GraphQLDescription("Name of the workflow behind a jnt:workflowTask whose process is still live, e.g. "
            + "\"One step publication\", in the viewer's language. Null otherwise.")
    public String getWorkflowName() {
        LiveWorkflow live = liveWorkflow();
        return live.task == null || live.task.getWorkflowDefinition() == null ? null : live.task.getWorkflowDefinition().getDisplayName();
    }

    @GraphQLField
    @GraphQLDescription("Who started the workflow behind a jnt:workflowTask whose process is still live, as a display "
            + "name. Null otherwise.")
    public String getWorkflowStartedBy() {
        try {
            Workflow workflow = liveWorkflow().workflow;
            return workflow == null || workflow.getStartUser() == null ? null : resolveUserDisplayName(workflow.getStartUser());
        } catch (RepositoryException e) {
            return null;
        }
    }

    @GraphQLField
    @GraphQLDescription("When the workflow behind a jnt:workflowTask whose process is still live was started, as an "
            + "ISO-8601 instant. Null otherwise.")
    public String getWorkflowStartDate() {
        Workflow workflow = liveWorkflow().workflow;
        return workflow == null || workflow.getStartTime() == null ? null : workflow.getStartTime().toInstant().toString();
    }

    @GraphQLField
    @GraphQLDescription("One-line workflow summary for a jnt:workflowTask whose process is still live, e.g. "
            + "\"en - One step publication started by anne on 7/20/26 - 1 content items involved\". The leading "
            + "language is the one the publication was REQUESTED in (see requestLanguage), not the viewer's; it "
            + "is left out entirely when the request's language cannot be resolved. The date is formatted in the "
            + "viewer's locale. Null for a plain jnt:task (no workflow at all), or if the underlying process can "
            + "no longer be resolved.")
    public String getWorkflowSummary() {
        try {
            LiveWorkflow live = liveWorkflow();
            if (live.task == null || live.task.getWorkflowDefinition() == null) {
                return null;
            }
            // Null once the process instance is no longer live in the jBPM session -- shouldn't
            // normally happen for a task whose process is still open, but isn't guaranteed, so
            // this degrades to "no summary" rather than erroring.
            Workflow workflow = live.workflow;
            if (workflow == null || workflow.getStartUser() == null || workflow.getStartTime() == null) {
                return null;
            }

            // The viewer's locale formats the date; the request's locale names the language.
            Locale viewerLocale = JahiaLocaleContextHolder.getLocale();
            String requestLanguage = getRequestLanguage();
            String startUserDisplayName = resolveUserDisplayName(workflow.getStartUser());
            String startDate = DateFormat.getDateInstance(DateFormat.SHORT, viewerLocale).format(workflow.getStartTime());
            // The same count getRequestItemCount() answers, off the same list getRequestItems()
            // draws from: the card states the count and then lists the items, and reading those
            // two off separate places is how "5 content items involved" ends up above four rows.
            Integer itemCount = getRequestItemCount();

            // Omitted, not defaulted to the viewer's language, when the request's is unknown.
            String languagePrefix = requestLanguage == null ? "" : requestLanguage + " - ";

            return languagePrefix + live.task.getWorkflowDefinition().getDisplayName()
                    + " started by " + startUserDisplayName + " on " + startDate
                    + " - " + (itemCount == null ? 0 : itemCount) + " content items involved";
        } catch (Exception e) {
            // Best-effort enrichment, not core task data: any failure here (a workflow-provider
            // hiccup, a process that vanished between the two lookups above) just means this one
            // summary line is missing from this row, not that the whole board query fails.
            return null;
        }
    }

    /**
     * The language the publication was requested in. Only the process records it: core's
     * {@code WorkflowService#startProcess} stores the session locale as the {@code locale}
     * variable; the task node has no language. Reads the same memoized process as
     * {@link #requestNodeIds()}, so null once the process has ended.
     */
    private Locale requestLocale() {
        Workflow workflow = liveWorkflow().workflow;
        if (workflow == null || workflow.getVariables() == null) {
            return null;
        }

        Object locale = workflow.getVariables().get("locale");
        if (locale instanceof Locale) {
            return (Locale) locale;
        }
        // The engine may return the persisted string instead: Locale#toString form ("fr_FR") or a
        // BCP-47 tag ("fr-FR"). forLanguageTag answers ROOT for the former, so split on both.
        if (locale instanceof String) {
            String value = ((String) locale).trim();
            if (value.isEmpty()) {
                return null;
            }
            String[] parts = value.split("[_-]", 3);
            return new Locale(parts[0], parts.length > 1 ? parts[1] : "", parts.length > 2 ? parts[2] : "");
        }
        return null;
    }

    @GraphQLField
    @GraphQLDescription("The language the publication behind this task was REQUESTED in, as its ISO code (\"en\", "
            + "\"fr\"), not the viewer's display language. Publishing is per-language, so this is what tells "
            + "apart two tasks for the same content in different languages. Null when there is no request to read: a plain "
            + "jnt:task, or a workflow task whose process has ended.")
    public String getRequestLanguage() {
        Locale locale = requestLocale();
        if (locale == null) {
            return null;
        }
        String language = locale.getLanguage();
        return language.isEmpty() ? null : language;
    }

    @GraphQLField
    @GraphQLDescription("How many content items the publication request behind this task covers. The workflow "
            + "engine's own count, so it includes items the viewer is not allowed to read. Null when there is no "
            + "request to count: a plain jnt:task, or a workflow task whose process has ended.")
    public Integer getRequestItemCount() {
        List<String> ids = requestNodeIds();
        return ids.isEmpty() ? null : ids.size();
    }

    /**
     * The content a publication request actually covers, which the task node does not record.
     *
     * <p>Starting a workflow on a selection keeps the whole selection in the process variable
     * {@code nodeIds} and puts only its FIRST entry on the task: core's
     * {@code WorkflowService#startProcess} sets {@code nodeId} to
     * {@code checkedNodeIds.iterator().next()}, and {@code JBPMTaskLifeCycleEventListener#createTask}
     * writes {@code targetNode} from that one id -- and builds the task's title from that one
     * node's name. So a five-item request reaches the board as a task naming one item, and
     * {@link #getTargets()}, which reads the JCR property, can only ever answer that one. The
     * other four exist solely in the engine.
     *
     * <p>Resolved through the viewer's own session, so an item they may not read is left out
     * rather than disclosed. {@link #getRequestItemCount()} stays the engine's full count, and a
     * list shorter than that count is the honest "some of this is not yours to see".
     *
     * <p>The decision remains one decision: {@code PublishWorkItemHandler} publishes the whole
     * {@code nodeIds} list in one go and the outcome belongs to the process, not to an item.
     * These are several things to look at before answering, not several things to answer.
     */
    @GraphQLField
    @GraphQLDescription("The content items of the publication request behind this task, resolved through the "
            + "viewer's own session so an item they cannot read is left out. Empty when there is no request: a "
            + "plain jnt:task, or a workflow task whose process has ended.")
    public List<GqlTaskTarget> getRequestItems(
            @GraphQLName("limit")
            @GraphQLDescription("At most how many items to resolve, for a caller that shows the first few and "
                    + "asks again for the rest. Omitting it, or passing anything below 1, resolves all of them.")
            Integer limit) {
        List<String> ids = requestNodeIds();
        if (ids.isEmpty()) {
            return Collections.emptyList();
        }

        int cap = (limit == null || limit < 1) ? ids.size() : limit;
        try {
            JCRSessionWrapper session = node.getSession();
            Locale requestLocale = requestLocale();
            List<GqlTaskTarget> items = new ArrayList<>();
            for (String id : ids) {
                if (items.size() >= cap) {
                    break;
                }
                try {
                    items.add(new GqlTaskTarget((JCRNodeWrapper) session.getNodeByIdentifier(id), requestLocale));
                } catch (ItemNotFoundException | PathNotFoundException e) {
                    // Deleted since the request was raised, or not this viewer's to read. The
                    // request still stands, and the count above still reports it.
                }
            }
            return items;
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to resolve the publication request's items", e);
        }
    }

    // The request's items as raw identifiers. Empty -- never null -- for every case that means
    // "there is no request here": a plain task, a process that has ended, and a live process
    // started by something other than WorkflowService#startProcess, which is the only thing that
    // sets nodeIds.
    private List<String> requestNodeIds() {
        Workflow workflow = liveWorkflow().workflow;
        if (workflow == null || workflow.getVariables() == null) {
            return Collections.emptyList();
        }
        Object nodeIds = workflow.getVariables().get("nodeIds");
        if (!(nodeIds instanceof List)) {
            return Collections.emptyList();
        }

        List<String> ids = new ArrayList<>();
        for (Object id : (List<?>) nodeIds) {
            if (id instanceof String) {
                ids.add((String) id);
            }
        }
        return ids;
    }

    private LiveWorkflow liveWorkflow() {
        LiveWorkflow memoized = liveWorkflow;
        if (memoized == null) {
            memoized = resolveLiveWorkflow();
            liveWorkflow = memoized;
        }
        return memoized;
    }

    private LiveWorkflow resolveLiveWorkflow() {
        try {
            if (!node.hasProperty("provider") || !node.hasProperty("taskId")) {
                // Plain jnt:task -- never had a workflow process to begin with.
                return LiveWorkflow.NONE;
            }
            Locale locale = JahiaLocaleContextHolder.getLocale();
            String provider = node.getPropertyAsString("provider");
            String taskId = node.getPropertyAsString("taskId");

            WorkflowService workflowService = WorkflowService.getInstance();
            WorkflowTask task = workflowService.getWorkflowTask(taskId, provider, locale);
            if (task == null) {
                return LiveWorkflow.NONE;
            }

            // Memoized per request (#64): every task of the same workflow process -- all the
            // review tasks of one publication, say -- resolves the identical Workflow, and
            // getWorkflow is a round trip to the workflow engine. The context also documents the
            // argument-order trap in the WorkflowService call it wraps.
            return new LiveWorkflow(task, context.workflow(provider, task.getProcessId(), locale, workflowService));
        } catch (Exception e) {
            // Same best-effort contract the fields reading this one have: a workflow-provider
            // hiccup costs this row its summary and its item list, not the whole board.
            return LiveWorkflow.NONE;
        }
    }

    @GraphQLField
    @GraphQLName("isAssignableToMe")
    @GraphQLDescription("Whether the current viewer is eligible to self-assign this task (owner-or-candidate), "
            + "independent of canReviewAll -- a reviewer can act on any task regardless of candidacy, but "
            + "\"Assign to me\" for a non-reviewer only makes sense when they're an eligible candidate")
    public boolean isAssignableToMe() {
        try {
            JCRSessionWrapper session = JCRSessionFactory.getInstance().getCurrentUserSession(Constants.EDIT_WORKSPACE);
            JahiaUser user = session.getUser();
            if (JahiaUserManagerService.isGuest(user)) {
                return false;
            }
            return TaskAuthorizationService.get().isOwnerOrCandidate(node, user, candidateIdentifiers(user));
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to resolve task assignability", e);
        }
    }

    @GraphQLField
    @GraphQLNonNull
    @GraphQLDescription("The current viewer's relationship to this task: \"assignee\" when they already own it, "
            + "\"candidate\" when they are listed in its candidates (directly, or through one of their groups), "
            + "\"none\" otherwise. Independent of canReviewAll -- a reviewer sees \"none\" on a task they are "
            + "neither assigned nor a candidate for, even though they may still act on it.")
    public String getViewerRole() {
        try {
            JCRSessionWrapper session = JCRSessionFactory.getInstance().getCurrentUserSession(Constants.EDIT_WORKSPACE);
            JahiaUser user = session.getUser();
            if (JahiaUserManagerService.isGuest(user)) {
                return ROLE_NONE;
            }
            TaskAuthorizationService authorizationService = TaskAuthorizationService.get();
            if (authorizationService.isAssignee(node, user)) {
                return ROLE_ASSIGNEE;
            }
            if (authorizationService.isCandidate(node, candidateIdentifiers(user))) {
                return ROLE_CANDIDATE;
            }
            return ROLE_NONE;
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to resolve the viewer's role on this task", e);
        }
    }

    @GraphQLField
    @GraphQLDescription("Display names of the principals eligible to take this task, resolved from its raw "
            + "candidates values (JCR paths of users and groups alike) to each principal's own displayable name "
            + "-- its jcr:title where one is set, its node name otherwise; a value that doesn't resolve to a node "
            + "the viewer can read is returned as-is. Empty when the task declares no candidates.")
    public List<String> getCandidateDisplayNames() {
        try {
            if (!node.hasProperty("candidates")) {
                return Collections.emptyList();
            }
            List<String> displayNames = new ArrayList<>();
            for (Value candidate : node.getProperty("candidates").getValues()) {
                displayNames.add(resolveCandidateDisplayName(candidate.getString()));
            }
            return displayNames;
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to resolve task candidate display names", e);
        }
    }

    /**
     * Every piece of content the task references, named rather than pathed.
     *
     * <p>targetNode is multi-valued and commonly holds more than one: three of the five tasks on
     * the bench site reference two nodes each. getTargetNode() answers only the first, resolved to
     * its page, because a preview link can only go to one place - this answers all of them, as
     * themselves. A reference whose target has been deleted is skipped rather than failing the row.
     */
    @GraphQLField
    @GraphQLDescription("Every piece of content this task is about, with the name and type a reader "
            + "recognises and where to go to act on it")
    public List<GqlTaskTarget> getTargets() {
        try {
            if (!node.hasProperty("targetNode")) {
                return Collections.emptyList();
            }

            List<GqlTaskTarget> targets = new ArrayList<>();
            JCRSessionWrapper session = node.getSession();
            for (Value value : node.getProperty("targetNode").isMultiple() ?
                    node.getProperty("targetNode").getValues() :
                    new Value[]{node.getProperty("targetNode").getValue()}) {
                try {
                    targets.add(new GqlTaskTarget((JCRNodeWrapper) session.getNodeByIdentifier(value.getString())));
                } catch (ItemNotFoundException e) {
                    // A weak reference whose target is gone. The task still makes sense without it.
                }
            }

            return targets;
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to resolve the task's targets", e);
        }
    }

    @GraphQLField
    @GraphQLDescription("The page this task is about (e.g. a page pending publication), if any -- resolved to the "
            + "nearest containing page when the workflow's actual target is a sub-node within one (an area's "
            + "content item, e.g. a slider slide or a news entry), since only pages have their own renderable URL")
    public GqlJcrNode getTargetNode() {
        try {
            if (!node.hasProperty("targetNode")) {
                return null;
            }
            JCRNodeWrapper target = resolveTargetNode(node);
            if (target == null) {
                return null;
            }
            JCRNodeWrapper renderable = isRenderablePage(target) ? target : findContainingPage(target);
            if (renderable == null) {
                renderable = target;
            }
            // Re-resolved through a session with an explicit locale: this class's own session
            // (opened without one, see TaskBoardQueryExtensions) makes GqlJcrNodeImpl#getUrl()
            // embed a literal "null" in place of the language segment (the exact same missing-
            // locale issue getTitle() above works around, just surfacing in core's URL builder
            // instead of ours).
            JCRSessionWrapper localizedSession = JCRSessionFactory.getInstance()
                    .getCurrentUserSession(Constants.EDIT_WORKSPACE, JahiaLocaleContextHolder.getLocale());
            return new GqlJcrNodeImpl(localizedSession.getNodeByIdentifier(renderable.getIdentifier()));
        } catch (ItemNotFoundException e) {
            // Weak reference target no longer exists.
            return null;
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to resolve task target node", e);
        }
    }

    // jnt:task#targetNode is MULTI-VALUED in the live definition -- a task legitimately references
    // several nodes (e.g. the two content items listed in the luxe demo's "revoie les textes" task),
    // even though this module's own definitions.cnd declares it single-valued. Property#getNode()
    // therefore throws ValueFormatException ("can only be retrieved as an array") and, because the
    // board surfaces any GraphQL error as fatal, a single such task blanks the whole screen.
    // Resolves the first target that still exists; the board only needs one renderable page.
    private static JCRNodeWrapper resolveTargetNode(JCRNodeWrapper task) throws RepositoryException {
        if (!task.getProperty("targetNode").isMultiple()) {
            return (JCRNodeWrapper) task.getProperty("targetNode").getNode();
        }

        JCRSessionWrapper session = task.getSession();
        for (Value value : task.getProperty("targetNode").getValues()) {
            try {
                return (JCRNodeWrapper) session.getNodeByIdentifier(value.getString());
            } catch (ItemNotFoundException e) {
                // Stale weak reference -- try the next target rather than failing the board.
            }
        }

        return null;
    }

    static boolean isRenderablePage(JCRNodeWrapper node) throws RepositoryException {
        return node.isNodeType("jnt:page") || node.isNodeType("jmix:mainResource");
    }

    // Same walk-up-to-the-nearest-page pattern as core's own NavigationHelper#lookUpParentPageNode
    // (private there, so reimplemented here rather than depended on).
    private static JCRNodeWrapper findContainingPage(JCRNodeWrapper node) throws RepositoryException {
        JCRNodeWrapper parent = node.getParent();
        while (true) {
            if (isRenderablePage(parent)) {
                return parent;
            }
            if ("/".equals(parent.getPath())) {
                return null;
            }
            parent = parent.getParent();
        }
    }

    /**
     * What the workflow engine still knows about one task, looked up once and shared.
     *
     * <p>Getting from a task NODE to its process takes two engine round trips, because the node
     * stores a {@code taskId} but no process id and {@code getWorkflowTask} has to answer that
     * first. {@link TaskBoardRequestContext#workflow} already memoizes the second trip across
     * rows, since every review task of one publication resolves the identical process; this
     * holder memoizes the first, which is per task and so has no sibling to share it with.
     *
     * <p>Both fields are nullable and {@link #NONE} carries neither: a plain {@code jnt:task}
     * never had a process, and a workflow task whose process has ended no longer resolves one.
     * Neither is an error -- the fields reading this degrade to null or to an empty list.
     */
    private static final class LiveWorkflow {

        private static final LiveWorkflow NONE = new LiveWorkflow(null, null);

        private final WorkflowTask task;
        private final Workflow workflow;

        private LiveWorkflow(WorkflowTask task, Workflow workflow) {
            this.task = task;
            this.workflow = workflow;
        }
    }

    static List<String> readPossibleOutcomes(JCRNodeWrapper node) {
        try {
            if (!node.hasProperty("possibleOutcomes")) {
                return Collections.emptyList();
            }
            List<String> outcomes = new ArrayList<>();
            for (Value value : node.getProperty("possibleOutcomes").getValues()) {
                outcomes.add(value.getString());
            }
            return outcomes;
        } catch (RepositoryException e) {
            throw new TaskGraphQLException("Unable to read task outcomes", e);
        }
    }
}
