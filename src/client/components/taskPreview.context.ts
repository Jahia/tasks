import {createContext, useContext} from 'react';
import type {ComponentType} from 'react';

/**
 * jContent's side panel (preview and details), when the host has one to lend.
 *
 * Provided by the Dashboard entry, which is built by webpack and can load the `@jahia/jcontent`
 * remote. The board is also bundled by Vite for the server views, where no such remote exists, so
 * it only ever reads this context and never imports jContent itself. Null on a jContent older than
 * 3.8.0, which does not export the panel: the task dialog then shows its list alone.
 */
export type TaskPreview = {
    /** jContent's ContentSidePanel: shows the selected node, nothing when none is selected. */
    Panel: ComponentType<{node: unknown}>;
    /** The GraphQL fragment the panel needs on its node (ContentSidePanelNode), with its dependencies. */
    nodeFragment: string;
    /** Opens the panel on a path, or closes it with null. */
    select: (path: string | null) => void;
    /** Called with the selected path whenever it changes, including from the panel's own close button. */
    subscribe: (listener: (path: string | null) => void) => () => void;
};

export const TaskPreviewContext = createContext<TaskPreview | null>(null);

export const useTaskPreview = (): TaskPreview | null => useContext(TaskPreviewContext);
