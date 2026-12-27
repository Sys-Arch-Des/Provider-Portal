// Headless tabs (WAI-ARIA tabs pattern, automatic activation): roving tabindex, ArrowLeft/Right
// wrap, Home/End jump, and selection follows focus. Ships no markup; the caller renders tabs and panels.

import { useId, useRef, type KeyboardEvent } from 'react';

export interface UseTabsOptions<V extends string> {
  tabs: readonly V[];
  value: V;
  onChange: (value: V) => void;
}

export function useTabs<V extends string>({ tabs, value, onChange }: UseTabsOptions<V>) {
  const baseId = useId();
  const refs = useRef(new Map<V, HTMLElement>());
  const tabId = (tab: V) => `${baseId}-tab-${tab}`;
  const panelId = (tab: V) => `${baseId}-panel-${tab}`;

  const select = (index: number) => {
    const next = tabs[(index + tabs.length) % tabs.length];
    onChange(next);
    refs.current.get(next)?.focus();
  };

  const onKeyDown = (e: KeyboardEvent<HTMLElement>, index: number) => {
    const target: Record<string, number> = {
      ArrowRight: index + 1,
      ArrowLeft: index - 1,
      Home: 0,
      End: tabs.length - 1,
    };
    if (!(e.key in target)) return;
    e.preventDefault();
    select(target[e.key]);
  };

  return {
    isSelected: (tab: V) => tab === value,
    getTabListProps: (label: string) => ({
      role: 'tablist' as const,
      'aria-label': label,
    }),
    getTabProps: (tab: V) => ({
      ref: (el: HTMLElement | null) => {
        if (el) refs.current.set(tab, el);
        else refs.current.delete(tab);
      },
      id: tabId(tab),
      type: 'button' as const,
      role: 'tab' as const,
      'aria-selected': tab === value,
      'aria-controls': panelId(tab),
      tabIndex: tab === value ? 0 : -1,
      onClick: () => onChange(tab),
      onKeyDown: (e: KeyboardEvent<HTMLElement>) => onKeyDown(e, tabs.indexOf(tab)),
    }),
    getPanelProps: (tab: V) => ({
      id: panelId(tab),
      role: 'tabpanel' as const,
      'aria-labelledby': tabId(tab),
      hidden: tab !== value,
      tabIndex: 0,
    }),
  };
}
