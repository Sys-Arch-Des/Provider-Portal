// Page for SRS 2.3 "Property profile". Composes the headless hooks with the
// presentational pieces; it has no backend calls of its own (FE-L02).
import { useCallback, type ReactNode } from 'react';
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { ConfirmDialog } from '../../../components/common/ConfirmDialog';
import { useConfirmDialog } from '../../../components/headless/useConfirmDialog';
import { countryName, useProfileEditor } from '../headless/useProfileEditor';
import { useGuestPreview } from '../hooks/useGuestPreview';
import { ssoName } from '../ssoName';

import { LogoUploader } from './LogoUploader';
import { ProfileForm } from './ProfileForm';
import { GuestPreviewCard } from './GuestPreviewCard';
import type { LogoView } from '../types';
import '../../../components/common/ui.css';
import './profile.css';

export interface ProfilePageLinks {
  passwordAndSignIn: string;
}

const DEFAULT_LINKS: ProfilePageLinks = { passwordAndSignIn: '/profile/password' };

export interface PropertyProfilePageProps {
  links?: ProfilePageLinks;
  /** The account feature's "Sign out" button, passed in by the page. */
  signOut?: ReactNode;
}

export function PropertyProfilePage({ links = DEFAULT_LINKS, signOut }: PropertyProfilePageProps) {
  const editor = useProfileEditor();
  const { profile, values, applyServerProfile } = editor;
  const moveDialog = useConfirmDialog();

  const preview = useGuestPreview(
    profile && values
      ? {
          displayName: profile.displayName,
          category: values.category,
          addressLine: values.addressLine,
          city: values.city,
          logoUrl: profile.logo?.url ?? null,
        }
      : null,
  );

  const onLogoUploaded = useCallback(
    (logo: LogoView) => applyServerProfile((p) => ({ ...p, logo })),
    [applyServerProfile],
  );

  // Changing the country of residence moves the account to another region (shard), so ask first
  // (Figma "2.3 Change country of residence"). Invalid forms skip the dialog: save() shows the errors.
  const submit = async () => {
    // Save stays focusable while saving (aria-disabled), so ignore a second submit here.
    if (editor.isSaving) return;
    if (profile && values && editor.changesCountry && editor.isValid) {
      const from = countryName(editor.countries, profile.countryOfResidence);
      const to = countryName(editor.countries, values.countryOfResidence);
      const answer = await moveDialog.confirm({
        title: `Move your account to ${to}?`,
        message:
          'Your country of residence decides where your account is stored, so we’ll move it. Your bookings, rooms ' +
          'and reviews stay the same, and you still sign in with the same email and phone.',
        cancelLabel: `Keep ${from}`,
        confirmLabel: 'Move account',
      });
      if (!answer.confirmed) {
        // "Keep <country>" (or Escape): put the saved country back; other edits stay unsaved in the form.
        editor.setField('countryOfResidence', profile.countryOfResidence);
        return;
      }
    }
    await editor.save();
  };

  if (editor.loadState === 'loading') {
    return (
      <div className="pp-page" aria-busy="true">
        <p className="pp-muted">Loading profile…</p>
      </div>
    );
  }
  if (editor.loadState === 'error' || !profile || !values) {
    return (
      <div className="pp-page">
        <p role="alert">We could not load your profile.</p>
        <Button onClick={editor.reload}>Try again</Button>
      </div>
    );
  }

  return (
    <div className="pp-page">
      <form
        className="pp-page__main"
        noValidate
        onSubmit={(e) => {
          e.preventDefault();
          void submit();
        }}
      >
        <h1 className="pp-page__title">Property profile</h1>

        <LogoUploader companyName={values.companyName} logo={profile.logo} onUploaded={onLogoUploaded} />
        <ProfileForm editor={editor} />

        {editor.notice && (
          <div
            className={`pp-notice pp-notice--${editor.notice.kind}`}
            role={editor.notice.kind === 'error' ? 'alert' : 'status'}
          >
            <span>{editor.notice.message}</span>
            {editor.notice.canReload && (
              <Button variant="link" onClick={editor.reload}>
                Reload
              </Button>
            )}
            {editor.notice.canRetry && (
              <Button variant="link" onClick={editor.save}>
                Try again
              </Button>
            )}
          </div>
        )}

        <div className="pp-actions">
          <div className="pp-actions__save">
            {/* aria-disabled instead of Button's busy (which sets disabled), so focus stays on Save while saving. */}
            <Button
              type="submit"
              variant="primary"
              aria-busy={editor.isSaving || undefined}
              aria-disabled={editor.isSaving || undefined}
              disabled={!editor.isDirty && !editor.isSaving}
            >
              {editor.isSaving ? (editor.changesCountry ? 'Moving account…' : 'Saving…') : 'Save changes'}
            </Button>
            <Button onClick={editor.discard} disabled={!editor.isDirty || editor.isSaving}>
              Discard
            </Button>
          </div>
          <div className="pp-actions__account">
            {editor.isSso ? (
              // SSO accounts have no password here, so no "Password and sign-in" link; say why instead.
              <span className="pp-muted">
                You sign in with {ssoName(profile.ssoProvider)}, so there is no password to manage here.
              </span>
            ) : (
              <Link to={links.passwordAndSignIn}>Password and sign-in</Link>
            )}
            {signOut}
          </div>
        </div>
      </form>

      <aside className="pp-page__side">
        <p className="pp-muted pp-side__label">How guests see you</p>
        {preview && <GuestPreviewCard preview={preview} />}
      </aside>

      <ConfirmDialog dialog={moveDialog} />
    </div>
  );
}
