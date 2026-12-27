// Style E empty state (Figma 4:88): a title, one sentence, and an optional action. Sits under a 1 px rule.
import type { ReactNode } from 'react';

export interface EmptyStateProps {
  title: string;
  text: string;
  action?: ReactNode;
}

export function EmptyState({ title, text, action }: EmptyStateProps) {
  return (
    <div className="ui-empty">
      <h2 className="ui-empty__title">{title}</h2>
      <p className="ui-empty__text">{text}</p>
      {action}
    </div>
  );
}
