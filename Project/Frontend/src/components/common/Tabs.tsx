// Style E page tabs (Figma 2:97) on top of the headless useTabs. Optional count badge per tab;
// the children render inside the panel of the active tab.
import type { ReactNode } from 'react';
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
  return (
    <div className={className}>
      <div className="ui-tabs" {...group.getTabListProps(label)}>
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
