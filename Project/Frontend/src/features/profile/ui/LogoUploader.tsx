// UI for the logo block. Behaviour comes from useLogoUpload.
import { Button } from '../../../components/common/Button';
import { initialsOf, useLogoUpload } from '../headless/useLogoUpload';
import type { LogoView } from '../types';

export interface LogoUploaderProps {
  companyName: string;
  logo: LogoView | null;
  onUploaded?: (logo: LogoView) => void;
}

export function LogoUploader({ companyName, logo, onUploaded }: LogoUploaderProps) {
  const u = useLogoUpload({ current: logo, onUploaded });
  return (
    <section className="pp-logo" aria-labelledby="pp-logo-title">
      <div className="pp-logo__tile" aria-hidden={!u.logoUrl}>
        {u.logoUrl ? (
          <img src={u.logoUrl} alt={`${companyName} logo`} />
        ) : (
          <span>{initialsOf(companyName)}</span>
        )}
      </div>
      <div className="pp-logo__body">
        <h2 id="pp-logo-title" className="pp-logo__title">
          Logo
        </h2>
        <p className="pp-muted">
          Shown at {u.displaySize} × {u.displaySize}. We resize and compress it for you.
        </p>
        <input {...u.inputProps} />
        <Button variant="link" onClick={u.openPicker} busy={u.isUploading}>
          {u.isUploading ? 'Uploading…' : u.logoUrl ? 'Replace logo' : 'Upload logo'}
        </Button>
        {u.error && (
          <div className="pp-logo__error">
            <p className="ui-field__error" role="alert">
              {u.error}
            </p>
            {u.canRetry && (
              <Button variant="link" onClick={u.retry}>
                Try again
              </Button>
            )}
          </div>
        )}
      </div>
    </section>
  );
}
