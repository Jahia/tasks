import org.jahia.services.workflow.WorkflowService

// Aborts the running workflows about content under PATH, and only those: abortAllWorkflows() would
// also end the requests of whatever else runs on the instance.

def workflowService = WorkflowService.getInstance()
workflowService.getHistoryWorkflowsByPath("PATH/%", Locale.ENGLISH).findAll { !it.isCompleted() }.each {
    workflowService.abortProcess(it.getProcessId(), it.getProvider())
}
workflowService.getHistoryWorkflowsByPath("PATH", Locale.ENGLISH).findAll { !it.isCompleted() }.each {
    workflowService.abortProcess(it.getProcessId(), it.getProvider())
}
