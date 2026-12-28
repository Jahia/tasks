import org.jahia.api.Constants
import org.jahia.services.content.JCRSessionFactory
import org.jahia.services.usermanager.JahiaUserManagerService
import org.jahia.services.workflow.WorkflowDefinition
import org.jahia.services.workflow.WorkflowService

// Starts a publication request on PATH as USER, the way that user's own Publish click would: the
// workflow records its session's user as the requester, which is who the Workflows screen shows.

def factory = JCRSessionFactory.getInstance()
def previous = factory.getCurrentUser()
factory.setCurrentUser(JahiaUserManagerService.getInstance().lookupUser("USER").getJahiaUser())
try {
    def session = factory.getCurrentUserSession(Constants.EDIT_WORKSPACE, Locale.ENGLISH)
    def workflowService = WorkflowService.getInstance()
    List<WorkflowDefinition> definitions = workflowService.getWorkflowDefinitionsForType("publish", Locale.ENGLISH)
    if (definitions.isEmpty()) {
        throw new IllegalStateException("No workflow of type 'publish' is installed on this instance")
    }
    // One step, when installed, so a single decision ends the request.
    def definition = definitions.find { it.getKey().contains('1-step') } ?: definitions.get(0)
    def processId = workflowService.startProcess([session.getNode("PATH").getIdentifier()], session,
            definition.getKey(), definition.getProvider(), new HashMap<String, Object>(), null)
    if (processId == null) {
        throw new IllegalStateException("startProcess returned null: USER may not start a publication on PATH")
    }
    return processId
} finally {
    factory.setCurrentUser(previous)
}
