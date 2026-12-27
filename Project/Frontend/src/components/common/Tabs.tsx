// Style E page tabs (Figma 2:97) on top of the headless useTabs. Optional count badge per tab;
// the children render inside the panel of the active tab.
import { useLayoutEffect, useRef, type ReactNode } from 'react';
import { useTabs } from '../headless/useTabs';

export interface TabItem<V extends string = string> {
  value: V;
  label: ReactNode;
  count?: number;
}

export interface TabsProps<V extends string> {
  label: string;
  tabs: readonly TabItem<V>[];
  value: V;
  onChange: (value: V) => void;
  className?: string;
  children?: ReactNode;
}

export function Tabs<V extends string>({ label, tabs, value, onChange, className, children }: TabsProps<V>) {
  const group = useTabs({ tabs: tabs.map((t) => t.value), value, onChange });
  const list = useRef<HTMLDivElement>(null);

  // On phones the tabs scroll sideways, so the selected one can be off the screen. Only the tabs scroll, never the page.
  useLayoutEffect(() => {
    const box = list.current?.getBoundingClientRect();
    const tab = list.current?.querySelector('[aria-selected="true"]')?.getBoundingClientRect();
    if (!list.current || !box || !tab) return;
    if (tab.right > box.right) list.current.scrollLeft += tab.right - box.right;
    else if (tab.left < box.left) list.current.scrollLeft -= box.left - tab.left;
  }, [value]);

  return (
    <div className={className}>
      <div ref={list} className="ui-tabs" {...group.getTabListProps(label)}>
        {tabs.map((t) => (
          <button key={t.value} className="ui-tab" {...group.getTabProps(t.value)}>
            {t.label}
            {t.count !== undefined && <span className="ui-tab__count">{t.count}</span>}
          </button>
        ))}
      </div>
      {tabs.map((t) => (
        <div key={t.value} {...group.getPanelProps(t.value)}>
          {group.isSelected(t.value) && children}
        </div>
      ))}
    </div>
  );
}
