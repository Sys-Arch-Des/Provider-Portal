import type { ReactNode } from 'react';
import { useTextField, type UseTextFieldOptions } from '../headless/useTextField';

export interface FieldProps extends UseTextFieldOptions {
  label: ReactNode;
  className?: string;
  /** Spread these props onto the input, select, or textarea. */
  children: (controlProps: ReturnType<typeof useTextField>['inputProps']) => ReactNode;
}

export function Field({ label, className, children, ...opts }: FieldProps) {
  const field = useTextField(opts);
  return (
    <div className={['ui-field', field.hasError && 'ui-field--error', className].filter(Boolean).join(' ')}>
      <label className="ui-field__label" {...field.labelProps}>{label}</label>
      {children(field.inputProps)}
      {opts.description && (
        <div className="ui-field__hint" {...field.descriptionProps}>{opts.description}</div>
      )}
      {opts.error && (
        <div className="ui-field__error" {...field.errorProps}>{opts.error}</div>
      )}
    </div>
  );
}
