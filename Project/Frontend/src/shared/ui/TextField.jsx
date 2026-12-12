// Reusable labelled text input (FE-M01) on top of the headless useTextField.
// className / inputClassName let a page restyle it (FE-U01).

import { useTextField } from '../../headless/useTextField';

export function TextField({
  label,
  className,
  inputClassName,
  type = 'text',
  autoComplete,
  inputMode,
  ...opts
}) {
  const f = useTextField(opts);
  return (
    <div className={['ui-field', f.hasError && 'ui-field--error', className].filter(Boolean).join(' ')}>
      <label className="ui-field__label" {...f.labelProps}>
        {label}
      </label>
      <input
        className={['ui-field__input', inputClassName].filter(Boolean).join(' ')}
        type={type}
        autoComplete={autoComplete}
        inputMode={inputMode}
        {...f.inputProps}
      />
      {opts.description && (
        <p className="ui-field__hint" {...f.descriptionProps}>
          {opts.description}
        </p>
      )}
      {opts.error && (
        <p className="ui-field__error" {...f.errorProps}>
          {opts.error}
        </p>
      )}
    </div>
  );
}
