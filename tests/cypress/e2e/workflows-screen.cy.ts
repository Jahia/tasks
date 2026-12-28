import {createSite, createUser, deleteSite, deleteUser, grantRoles} from '@jahia/cypress';
import {TEST_SITE_KEY, TEST_TEMPLATE_SET} from '../support/constants';

// The Workflows screen that replaces jContent's GWT workflow dashboard (route /workflow): who sees
// a running publication request, and the one-click review.
const SITE_PATH = `/sites/${TEST_SITE_KEY}`;
const HOME_PATH = `${SITE_PATH}/home`;
const REQUESTER = 'wf-e2e-requester';
const REVIEWER = 'wf-e2e-reviewer';
const PASSWORD = 'password';

type DashboardRow = {processId: string; targetPath: string; startedByMe: boolean; canReview: boolean};

const dashboardRows = (siteKey: string | null) => cy.apollo({
    queryFile: 'graphql/workflowDashboard.query.graphql',
    variables: {siteKey}
}).then(({data}) => data.workflowDashboard as DashboardRow[]);

const openScreen = (user: string, password: string, siteLabel: string) => {
    cy.login(user, password);
    cy.visit('/jahia/workflow');
    cy.get('[data-sel-role="workflow-site-filter"]', {timeout: 30000}).click();
    cy.contains('.moonstone-menuItem', siteLabel).click();
};

const requestRow = () => cy.contains('[data-sel-role="workflow-table"] tr', HOME_PATH, {timeout: 20000});

describe('Workflows screen', () => {
    before(() => {
        createSite(TEST_SITE_KEY, {templateSet: TEST_TEMPLATE_SET, serverName: TEST_SITE_KEY, locale: 'en'});
        createUser(REQUESTER, PASSWORD);
        createUser(REVIEWER, PASSWORD);
        grantRoles(SITE_PATH, ['editor'], REQUESTER, 'USER');
        grantRoles(SITE_PATH, ['editor', 'reviewer'], REVIEWER, 'USER');
        cy.executeGroovy('groovy/startPublicationRequestAs.groovy', {USER: REQUESTER, PATH: HOME_PATH});

        // The task node is written by the engine's task listener: polled, not assumed.
        cy.waitUntil(() => dashboardRows(TEST_SITE_KEY).then(rows => rows.some(row => row.targetPath === HOME_PATH)),
            {timeout: 30000, interval: 1000, errorMsg: 'The publication request did not reach the dashboard'});
    });

    after(() => {
        cy.executeGroovy('groovy/abortWorkflowsUnder.groovy', {PATH: SITE_PATH});
        deleteUser(REQUESTER);
        deleteUser(REVIEWER);
        deleteSite(TEST_SITE_KEY);
    });

    it('shows the requester their own request, without a Review button', () => {
        openScreen(REQUESTER, PASSWORD, TEST_SITE_KEY);
        requestRow().within(() => {
            cy.get('[data-sel-role="workflow-preview"]').should('exist');
            cy.get('[data-sel-role="workflow-review"]').should('not.exist');
        });
    });

    it('shows root every site\'s requests under All sites', () => {
        openScreen('root', Cypress.env('SUPER_USER_PASSWORD'), 'All sites');
        requestRow().find('[data-sel-role="workflow-review"]').should('exist');
    });

    it('lets the reviewer accept the request in one click', () => {
        openScreen(REVIEWER, PASSWORD, TEST_SITE_KEY);
        requestRow().find('[data-sel-role="workflow-review"]').click();

        // Accept and Reject straight away: no Assign, no Start.
        cy.get('[data-sel-role="task-decision-hint"]').should('not.exist');
        cy.get('[data-sel-role="task-decision"][data-sel-outcome="accept"]').click();
        cy.get('[data-sel-role="task-decision-confirm-button"]').click();

        cy.get('[data-sel-role="workflow-empty"]', {timeout: 20000}).should('be.visible');
        dashboardRows(TEST_SITE_KEY).then(rows => {
            expect(rows.filter(row => row.targetPath === HOME_PATH), 'request rows left').to.have.length(0);
        });
    });
});
