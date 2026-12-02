import {useEffect, useMemo, useState} from 'react';
import {Button, Chip, Edit, Input, Loader, Modal, ModalBody, ModalFooter, ModalHeader, Page, Typography, Visibility} from '@jahia/moonstone';
import {callGraphQL} from '../lib/graphqlClient';
import {CLOSED_STATE, TASK_REQUEST_ITEMS_QUERY} from './taskBoard.shared';
import type {TaskBoardNode, TaskRequestItemsQueryResult, TaskScope, TaskTarget} from './taskBoard.shared';
import {
    counterpartyLabel,
    counterpartyName,
    descriptionWithoutPaths,
    dueTone,
    formatCreatedDate,
    formatDueDate,
    jcontentLanguage,
    locationUrl,
    preferListView,
    STATE_CHIP_COLOR,
    stateLabel,
    TaskActions
} from './taskPresentation.client';
import {useTaskPreview} from './taskPreview.context';

/** The items a task covers: the whole publication request for a workflow task, its targets otherwise. */
export function taskItemCount(task: TaskBoardNode): number {
    return task.requestItemCount ?? task.targets.length;
}

/**
 * One line saying how many items a task covers, by type when the card holds every item.
 *
 * A card receives only the first few items of a request (REQUEST_ITEMS_ON_A_CARD), so a breakdown
 * built from them would understate the others; past that it says the count alone.
 */
export function taskItemsSummary(task: TaskBoardNode): string | null {
    const count = taskItemCount(task);
    if (count === 0) {
        return null;
    }

    const known = task.requestItemCount === null || task.requestItemCount === undefined ? task.targets : task.requestItems;
    const total = `${count} ${count === 1 ? 'item' : 'items'}`;
    if (known.length < count) {
        return total;
    }

    const byType = new Map<string, number>();
    known.forEach(item => byType.set(item.typeName, (byType.get(item.typeName) ?? 0) + 1));
    if (byType.size < 2) {
        return byType.size === 1 ? `${total} · ${[...byType.keys()][0]}` : total;
    }

    return `${total} · ${[...byType].map(([type, n]) => `${n} ${type}`).join(', ')}`;
}

type TreeRow = {item: TaskTarget; depth: number};

/**
 * The items in tree order: each one right after the item that contains it, indented one level.
 *
 * "Contains" is read from the paths: an item's parent is the nearest other item of the request
 * whose path is an ancestor of its own, so subpages sit under their page and a page's sections
 * under the page. An item whose ancestors are not in the request starts at the top level.
 */
export function asTree(items: TaskTarget[]): TreeRow[] {
    const byPath = new Map(items.map(item => [item.path, item]));
    const parentOf = (item: TaskTarget): TaskTarget | null => {
        for (let path = item.path.slice(0, item.path.lastIndexOf('/')); path.length > 0; path = path.slice(0, path.lastIndexOf('/'))) {
            const parent = byPath.get(path);
            if (parent) {
                return parent;
            }
        }

        return null;
    };

    const children = new Map<string | null, TaskTarget[]>();
    items.forEach(item => {
        const key = parentOf(item)?.path ?? null;
        children.set(key, [...(children.get(key) ?? []), item]);
    });

    const rows: TreeRow[] = [];
    const visit = (key: string | null, depth: number) => {
        (children.get(key) ?? []).forEach(item => {
            rows.push({item, depth});
            visit(item.path, depth + 1);
        });
    };
    visit(null, 0);
    return rows;
}

/** The rows matching a filter, with the items that contain them, so a match keeps its place in the tree. */
function filterTree(rows: TreeRow[], term: string): TreeRow[] {
    const matches = (item: TaskTarget) => `${item.displayName} ${item.typeName}`.toLowerCase().includes(term);
    const kept = new Set<string>();
    rows.forEach(({item}) => {
        if (matches(item)) {
            rows.forEach(({item: candidate}) => {
                if (item.path === candidate.path || item.path.startsWith(`${candidate.path}/`)) {
                    kept.add(candidate.path);
                }
            });
        }
    });
    return rows.filter(({item}) => kept.has(item.path));
}

type TaskItemListProps = {
    rows: TreeRow[];
    isClosed: boolean;
    selectedUuid: string | null;
    /** Absent when jContent lends no side panel: the names are then plain text. */
    onSelect?: (item: TaskTarget) => void;
};

function TaskItemList({rows, isClosed, selectedUuid, onSelect}: Readonly<TaskItemListProps>) {
    const language = jcontentLanguage();
    return (
        <ul className="task-detail__items">
            {rows.map(({item: target, depth}) => {
                const location = locationUrl(target, language);
                return (
                    <li
                        key={target.uuid}
                        className={`task-detail__item${depth > 0 ? ' task-detail__item--child' : ''}${target.uuid === selectedUuid ? ' task-detail__item--selected' : ''}`}
                        style={{paddingLeft: `calc(${depth} * var(--spacing-large))`}}
                        data-sel-depth={depth}
                    >
                        <div className="task-detail__item-name">
                            {target.isPage && <Page className="task-detail__page-icon" size="small" aria-hidden="true" data-sel-role="target-page-icon"/>}
                            {/* The name shows the item in jContent's side panel; the eye icon still
                                opens the whole page in a new tab. */}
                            {onSelect ? (
                                <button
                                    type="button"
                                    className="task-detail__item-link"
                                    aria-pressed={target.uuid === selectedUuid}
                                    data-sel-role="target-show-preview"
                                    onClick={() => onSelect(target)}
                                >
                                    <Typography component="span" weight={depth === 0 ? 'semiBold' : 'default'} variant="body">
                                        {target.displayName}
                                    </Typography>
                                </button>
                            ) : (
                                <Typography component="span" weight={depth === 0 ? 'semiBold' : 'default'} variant="body" className="task-detail__item-label">
                                    {target.displayName}
                                </Typography>
                            )}
                            <Typography component="span" variant="caption" weight="light">
                                {target.typeName}
                            </Typography>
                        </div>
                        {/* Two fixed slots, so the icons line up down the list even on a row that
                            has only one of them. None on a closed task: the items stay named as the
                            record of the work, but there is nothing left to do to them. */}
                        <span className="task-detail__item-action">
                            {target.previewUrl && !isClosed && (
                                <Button
                                    size="default"
                                    variant="ghost"
                                    icon={<Visibility/>}
                                    aria-label={`Preview ${target.displayName}`}
                                    title="Preview"
                                    data-sel-role="target-preview"
                                    onClick={() => window.open(target.previewUrl!, '_blank', 'noopener,noreferrer')}
                                />
                            )}
                        </span>
                        <span className="task-detail__item-action">
                            {location && !isClosed && (
                                <Button
                                    size="default"
                                    variant="ghost"
                                    icon={<Edit/>}
                                    aria-label={`Edit ${target.displayName}`}
                                    title="Edit"
                                    data-sel-role="target-edit"
                                    data-sel-target-in-page={String(target.inPage)}
                                    onClick={() => {
                                        // A new tab keeps the reader's place in the list of tasks;
                                        // preferListView writes localStorage, which that tab reads.
                                        preferListView(location.site, location.mode);
                                        window.open(location.url, '_blank', 'noopener');
                                    }}
                                />
                            )}
                        </span>
                    </li>
                );
            })}
        </ul>
    );
}

type TaskDetailModalProps = {
    task: TaskBoardNode;
    scope: TaskScope;
    currentUserKey: string;
    canReviewAll: boolean;
    isBusy: boolean;
    graphqlEndpoint: string;
    onAction: (mutation: string, variables: Record<string, unknown>) => void;
    onClose: () => void;
};

/**
 * The complete task: every item it covers, with Preview and Edit on each, and the task's actions.
 *
 * Shared by the board card and the list row, which show only a summary of the items. A publication
 * request's full list is fetched when the modal opens (the card holds only its first items).
 */
export default function TaskDetailModal({task, scope, currentUserKey, canReviewAll, isBusy, graphqlEndpoint, onAction, onClose}: Readonly<TaskDetailModalProps>) {
    const hasRequest = task.requestItemCount !== null && task.requestItemCount !== undefined;
    const isClosed = task.state === CLOSED_STATE;
    const [items, setItems] = useState<TaskTarget[] | null>(hasRequest ? null : task.targets);
    const [loadError, setLoadError] = useState<string | null>(null);
    const [filter, setFilter] = useState('');
    const preview = useTaskPreview();
    const [selected, setSelected] = useState<TaskTarget | null>(null);
    const [panelNode, setPanelNode] = useState<unknown>(null);
    const [panelError, setPanelError] = useState<string | null>(null);

    // The panel's selection lives in the shell's store: follow it, so its own close button clears
    // the highlighted row, and close it when the dialog goes.
    useEffect(() => {
        if (!preview) {
            return undefined;
        }

        const unsubscribe = preview.subscribe(path => {
            if (path === null) {
                setSelected(null);
                setPanelNode(null);
            }
        });
        return () => {
            unsubscribe();
            preview.select(null);
        };
    }, [preview]);

    const showInPanel = (item: TaskTarget) => {
        if (!preview) {
            return;
        }

        setSelected(item);
        setPanelError(null);
        callGraphQL<{jcr: {nodeByPath: unknown}}>(
            graphqlEndpoint,
            `query TaskPreviewNode($path: String!) { jcr(workspace: EDIT) { nodeByPath(path: $path) { ...ContentSidePanelNode } } } ${preview.nodeFragment}`,
            {path: item.path}
        )
            .then(data => {
                setPanelNode(data.jcr.nodeByPath);
                preview.select(item.path);
            })
            .catch(error => setPanelError(error instanceof Error ? error.message : String(error)));
    };

    useEffect(() => {
        if (!hasRequest) {
            return;
        }

        let isCurrent = true;
        callGraphQL<TaskRequestItemsQueryResult>(graphqlEndpoint, TASK_REQUEST_ITEMS_QUERY, {id: task.id})
            .then(data => isCurrent && setItems(data.task.requestItems))
            .catch(error => isCurrent && setLoadError(error instanceof Error ? error.message : String(error)));
        return () => {
            isCurrent = false;
        };
    }, [graphqlEndpoint, hasRequest, task.id]);

    const tree = useMemo(() => (items ? asTree(items) : null), [items]);
    const shown = useMemo(() => {
        const term = filter.trim().toLowerCase();
        return tree && term ? filterTree(tree, term) : tree;
    }, [tree, filter]);

    const count = taskItemCount(task);
    const unreadable = hasRequest && items ? count - items.length : 0;
    const createdDate = formatCreatedDate(task.createdDate);
    const closedDate = formatCreatedDate(task.closedDate);
    const dueLabel = formatDueDate(task.dueDate);
    const tone = dueTone(task.dueDate);
    const description = descriptionWithoutPaths(task.description);
    const targetTitle = task.targetNode?.property?.value;

    return (
        <Modal isOpen size={preview ? 'full' : 'large'} data-sel-role="task-detail" onOpenChange={isOpen => !isOpen && onClose()}>
            <>
                <ModalHeader title={task.title ?? 'Untitled task'} className="task-detail__header">
                    <div className="task-detail__chips">
                        <Chip label={stateLabel(task.state)} color={(task.state && STATE_CHIP_COLOR[task.state]) || 'default'}/>
                        {task.requestLanguage && <Chip label={task.requestLanguage.toUpperCase()} color="reassuring"/>}
                    </div>
                </ModalHeader>
                <ModalBody className={preview ? 'task-detail__layout' : 'task-detail__single'}>
                    <div className="task-detail__body">
                    <Typography component="p" variant="caption" weight="light">
                        {[
                            `${counterpartyLabel(scope)}: ${counterpartyName(task, scope)}`,
                            ...(createdDate ? [`Raised on ${createdDate}`] : []),
                            ...(dueLabel && tone ? [tone === 'late' ? `Overdue since ${dueLabel}` : `Due ${dueLabel}`] : []),
                            ...(closedDate ? [`Closed on ${closedDate}`] : [])
                        ].join(' · ')}
                    </Typography>
                    {targetTitle && task.targetNode?.url && (
                        <a className="task-board__target-link" href={task.targetNode.url} target="_blank" rel="noopener noreferrer">
                            {targetTitle}
                        </a>
                    )}
                    {task.workflowSummary && <Typography component="p" variant="body">{task.workflowSummary}</Typography>}
                    {description && description !== task.workflowSummary && (
                        <Typography component="p" variant="body" className="task-detail__description">{description}</Typography>
                    )}
                    {count > 0 && (
                        <div className="task-detail__items-header">
                            <Typography component="p" variant="body" weight="semiBold">
                                {hasRequest ? `In this request (${count})` : `Items (${count})`}
                            </Typography>
                            <Input
                                variant="search"
                                placeholder="Filter items"
                                value={filter}
                                data-sel-role="task-detail-filter"
                                onChange={event => setFilter(event.target.value)}
                                onClear={() => setFilter('')}
                            />
                        </div>
                    )}
                    {loadError && (
                        <Typography component="p" variant="caption" className="task-board__targets-note">
                            {`Could not load the items of this request: ${loadError}`}
                        </Typography>
                    )}
                    {!shown && !loadError && <Loader size="small"/>}
                    {shown && shown.length > 0 && (
                        <TaskItemList rows={shown} isClosed={isClosed} selectedUuid={selected?.uuid ?? null} onSelect={preview ? showInPanel : undefined}/>
                    )}
                    {shown && shown.length === 0 && filter && (
                        <Typography component="p" variant="caption" weight="light">No item matches this filter.</Typography>
                    )}
                    {/* Said outright rather than left as a shorter list, which would understate
                        what the decision covers. */}
                    {unreadable > 0 && (
                        <Typography component="p" variant="caption" weight="light" className="task-board__targets-note">
                            {`${unreadable} of the ${count} items in this request are not yours to open`}
                        </Typography>
                    )}
                    </div>
                    {preview && (
                        <div className="task-detail__panel" data-sel-role="task-item-preview" data-sel-path={selected?.path ?? ''}>
                            {panelError && (
                                <Typography component="p" variant="caption" className="task-board__targets-note">
                                    {`Could not load this item: ${panelError}`}
                                </Typography>
                            )}
                            {panelNode ? <preview.Panel node={panelNode}/> : !panelError && (
                                <Typography variant="body" weight="light" className="task-detail__panel-empty">
                                    Click the name of an item to preview it here.
                                </Typography>
                            )}
                        </div>
                    )}
                </ModalBody>
                <ModalFooter className="task-detail__footer">
                    <Button label="Close" variant="ghost" data-sel-role="task-detail-close" onClick={onClose}/>
                    <TaskActions
                        task={task}
                        currentUserKey={currentUserKey}
                        canReviewAll={canReviewAll}
                        isBusy={isBusy}
                        offerPreview={!hasRequest}
                        onAction={(mutation, variables) => {
                            onAction(mutation, variables);
                            onClose();
                        }}
                    />
                </ModalFooter>
            </>
        </Modal>
    );
}
