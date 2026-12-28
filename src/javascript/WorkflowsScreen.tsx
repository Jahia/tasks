import {useCallback, useEffect, useMemo, useState} from 'react';
import {Banner, Button, DataTable, Dropdown, EmptyData, Header, LayoutModule, Loader, Typography, Visibility, Workflow} from '@jahia/moonstone';
import type {DataTableColumn} from '@jahia/moonstone/DataTable';
import {callGraphQL} from '../client/lib/graphqlClient';
import {WORKFLOW_DASHBOARD_QUERY, WORKFLOW_SITES_QUERY} from '../client/components/taskBoard.shared';
import type {WorkflowDashboardQueryResult, WorkflowDashboardRow, WorkflowSitesQueryResult} from '../client/components/taskBoard.shared';
import TaskDetailModal from '../client/components/TaskDetailModal.client';
import {TaskPreviewContext} from '../client/components/taskPreview.context';
import type {TaskPreview} from '../client/components/taskPreview.context';
import {loadTaskPreview} from './TasksDashboardApp';
import '../client/components/TaskBoard.client.css';

const GRAPHQL_ENDPOINT = '/modules/graphql';
const ALL_SITES = '*';

type ShellI18n = {
    loadNamespaces: (namespace: string) => Promise<unknown>;
    t: (key: string, options?: Record<string, unknown>) => string;
};

type ShellState = {site?: string; language?: string; uilang?: string};

const shell = globalThis as unknown as {jahia?: {i18n?: ShellI18n; reduxStore?: {getState: () => ShellState}}};

/** jContent's current site and languages, read once: the screen opens on the site the editor was in. */
function shellState(): ShellState {
    return shell.jahia?.reduxStore?.getState() ?? {};
}

type Row = WorkflowDashboardRow & {actions: null};

type Load =
    | {status: 'loading'}
    | {status: 'error'; message: string}
    | {status: 'ready'; data: WorkflowDashboardQueryResult};

/**
 * The Workflows screen, which replaces jContent's GWT workflow dashboard: the running workflows the
 * viewer can review or started. Which rows exist and which can be reviewed is the server's answer
 * (workflowDashboard); this screen only filters by site and opens the review.
 */
export function WorkflowsScreen() {
    const {site, language, uilang} = useMemo(shellState, []);
    const [ready, setReady] = useState(false);
    const [siteKey, setSiteKey] = useState<string>(site ?? ALL_SITES);
    const [sites, setSites] = useState<{name: string; displayName: string}[]>([]);
    const [load, setLoad] = useState<Load>({status: 'loading'});
    const [reviewing, setReviewing] = useState<string | null>(null);
    const [busy, setBusy] = useState(false);
    const [actionError, setActionError] = useState<string | null>(null);
    const [preview, setPreview] = useState<TaskPreview | null>(null);

    const t = useCallback((key: string, options?: Record<string, unknown>) =>
        (ready && shell.jahia?.i18n ? shell.jahia.i18n.t(`tasks:workflows.${key}`, options) : ''), [ready]);

    useEffect(() => {
        let cancelled = false;
        Promise.resolve(shell.jahia?.i18n?.loadNamespaces('tasks')).finally(() => !cancelled && setReady(true));
        loadTaskPreview().then(loaded => !cancelled && setPreview(loaded));
        callGraphQL<WorkflowSitesQueryResult>(GRAPHQL_ENDPOINT, WORKFLOW_SITES_QUERY, {})
            .then(data => !cancelled && setSites((data.jcr.nodeByPath?.children.nodes ?? []).filter(s => s.name !== 'systemsite')))
            .catch(() => !cancelled && setSites([]));
        return () => {
            cancelled = true;
        };
    }, []);

    const refresh = useCallback(() => callGraphQL<WorkflowDashboardQueryResult>(GRAPHQL_ENDPOINT, WORKFLOW_DASHBOARD_QUERY,
        {siteKey: siteKey === ALL_SITES ? null : siteKey, language: language ?? null})
        .then(data => setLoad({status: 'ready', data}))
        .catch(e => setLoad({status: 'error', message: e instanceof Error ? e.message : String(e)})), [siteKey, language]);

    useEffect(() => {
        setLoad({status: 'loading'});
        refresh();
    }, [refresh]);

    const onAction = useCallback((mutation: string, variables: Record<string, unknown>) => {
        setBusy(true);
        setActionError(null);
        callGraphQL(GRAPHQL_ENDPOINT, mutation, variables)
            .then(refresh)
            .catch(e => setActionError(e instanceof Error ? e.message : String(e)))
            .finally(() => setBusy(false));
    }, [refresh]);

    const dateFormat = useMemo(() => new Intl.DateTimeFormat(uilang ?? undefined, {dateStyle: 'medium', timeStyle: 'short'}), [uilang]);

    const rows: Row[] = useMemo(() => (load.status === 'ready' ? load.data.workflowDashboard.map(row => ({...row, actions: null})) : []), [load]);
    const reviewed = rows.find(row => row.processId === reviewing)?.task ?? null;

    const columns: Array<DataTableColumn<Row>> = useMemo(() => [
        {
            key: 'workflowName',
            isSortable: true,
            label: t('columns.workflow'),
            render: ({data}) => (
                <div className="task-list__task-cell">
                    <Typography variant="body" weight="semiBold" className="task-list__ellipsis">{data.workflowName ?? ''}</Typography>
                    {data.title && <Typography variant="caption" weight="light" className="task-list__ellipsis">{data.title}</Typography>}
                </div>
            )
        },
        {
            key: 'targetPath',
            isSortable: true,
            label: t('columns.path'),
            render: ({data}) => <Typography variant="body" className="task-list__ellipsis" title={data.targetPath}>{data.targetPath}</Typography>
        },
        {
            key: 'startedAt',
            isSortable: true,
            label: t('columns.startedOn'),
            width: '200px',
            render: ({data}) => <Typography variant="body">{data.startedAt ? dateFormat.format(new Date(data.startedAt)) : ''}</Typography>
        },
        {
            key: 'startedBy',
            isSortable: true,
            label: t('columns.startedBy'),
            width: '180px',
            render: ({data}) => <Typography variant="body">{data.startedBy ?? ''}</Typography>
        },
        {
            key: 'actions',
            label: t('columns.actions'),
            width: '160px',
            render: ({data}) => (
                <div className="task-list__actions-cell">
                    {data.previewUrl && (
                        <Button
                            variant="ghost"
                            icon={<Visibility/>}
                            aria-label={t('preview')}
                            title={t('preview')}
                            data-sel-role="workflow-preview"
                            onClick={() => window.open(data.previewUrl ?? '', '_blank', 'noopener,noreferrer')}
                        />
                    )}
                    {data.canReview && data.task && (
                        <Button
                            label={t('review')}
                            color="accent"
                            data-sel-role="workflow-review"
                            onClick={() => setReviewing(data.processId)}
                        />
                    )}
                </div>
            )
        }
    ], [t, dateFormat]);

    const siteOptions = useMemo(() => [
        {label: t('allSites'), value: ALL_SITES},
        ...sites.map(s => ({label: s.displayName || s.name, value: s.name}))
    ], [sites, t]);

    if (!ready) {
        return <Loader/>;
    }

    const body = (
        <div className="workflows-screen">
            <div data-sel-role="workflow-site-filter">
                <Dropdown
                    data={siteOptions}
                    value={siteKey}
                    label={siteOptions.find(o => o.value === siteKey)?.label ?? siteKey}
                    variant="outlined"
                    onChange={(_e, item) => item.value && setSiteKey(item.value)}
                />
            </div>
            {actionError && <Banner variant="danger" title={t('actionError')}>{actionError}</Banner>}
            {load.status === 'loading' && <Loader/>}
            {load.status === 'error' && <Banner variant="danger" title={t('error')}>{load.message}</Banner>}
            {load.status === 'ready' && rows.length === 0 && (
                <EmptyData icon={<Workflow size="big"/>} title={t('empty.title')} message={t('empty.message')} data-sel-role="workflow-empty"/>
            )}
            {load.status === 'ready' && rows.length > 0 && (
                <div data-sel-role="workflow-table">
                    <DataTable
                        enableSorting
                        enablePagination
                        defaultSortBy="startedAt"
                        defaultSortDirection="descending"
                        data={rows}
                        columns={columns}
                        primaryKey="processId"
                        i18n={{itemsPerPage: t('itemsPerPage'), of: t('of')}}
                    />
                </div>
            )}
        </div>
    );

    return (
        <TaskPreviewContext.Provider value={preview}>
            <LayoutModule
                content={(
                    <div className="workflows-screen__layout">
                        <Header title={t('title')}/>
                        {body}
                    </div>
                )}
            />
            {reviewed && load.status === 'ready' && (
                <TaskDetailModal
                    directReview
                    task={reviewed}
                    currentUserKey={load.data.taskBoardCurrentUserKey}
                    canReviewAll={load.data.taskBoardCanReviewAll}
                    isBusy={busy}
                    graphqlEndpoint={GRAPHQL_ENDPOINT}
                    onAction={onAction}
                    onClose={() => setReviewing(null)}
                />
            )}
        </TaskPreviewContext.Provider>
    );
}
