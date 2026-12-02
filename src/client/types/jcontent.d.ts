// The parts of the `@jahia/jcontent` federation remote this module reads, all from jContent 3.8.0.
// Typed as optional: on an older jContent the remote loads but does not export them.
declare module '@jahia/jcontent' {
    import type {ComponentType} from 'react';

    export const ContentSidePanel: ComponentType<{node: unknown}> | undefined;
    export const ContentSidePanelNodeFragment: {loc?: {source: {body: string}}} | undefined;
    export const cmSetSidePanelSelection: ((path: string | null) => unknown) | undefined;
}
