// Headless business component: logo upload (PP-PROFILE-M01).
// Validates on the client, uploads, and reports the processed logo.
// The backend resizes and compresses it to a WebP that fits in 256x256, keeping its proportions and transparency.

import { useCallback, useState } from 'react';
import { useFilePicker } from '../../../components/headless/useFilePicker';
import { useProfileApi } from '../services/ProfileApiContext';
import { toProfileApiError } from '../services/profileApi';
import type { LogoView } from '../types';

export const LOGO_ACCEPT = ['image/jpeg', 'image/png', 'image/webp'];
export const LOGO_MAX_BYTES = 5 * 1024 * 1024; // [GUESS] design §5.2
export const LOGO_DISPLAY_SIZE = 240; // as shown in the design screenshot

export function initialsOf(name: string): string {
  const words = name
    .replace(/[^\p{L}\p{N}\s]/gu, ' ')
    .split(/\s+/)
    .filter(Boolean);
  return ((words[0]?.[0] ?? '') + (words[1]?.[0] ?? '')).toUpperCase() || '?';
}

export interface UseLogoUploadOptions {
  current: LogoView | null;
  onUploaded?: (logo: LogoView) => void;
}

export function useLogoUpload({ current, onUploaded }: UseLogoUploadOptions) {
  const api = useProfileApi();
  const [isUploading, setIsUploading] = useState(false);
  const [uploadError, setUploadError] = useState<string | null>(null);
  // The file whose upload failed with a retryable error (network, 5xx), so "Try again" can resend it.
  const [failedFile, setFailedFile] = useState<File | null>(null);

  const upload = useCallback(
    async (file: File) => {
      setIsUploading(true);
      setUploadError(null);
      setFailedFile(null);
      try {
        const logo = await api.uploadLogo(file);
        onUploaded?.(logo);
      } catch (e) {
        const err = toProfileApiError(e);
        setUploadError(err.status === 0 ? 'The upload failed: could not reach the server.' : err.message);
        if (err.retryable) setFailedFile(file);
      } finally {
        setIsUploading(false);
      }
    },
    [api, onUploaded],
  );

  const picker = useFilePicker({
    accept: LOGO_ACCEPT,
    maxBytes: LOGO_MAX_BYTES,
    onFile: (file) => {
      void upload(file);
    },
  });
  const { error: pickerError, setError: setPickerError } = picker;

  // Resends the file that failed. (A new pick also clears the failure; a rejected pick hides the retry.)
  const retry = useCallback(() => {
    if (!failedFile) return;
    setPickerError(null);
    void upload(failedFile);
  }, [failedFile, setPickerError, upload]);

  return {
    logoUrl: current?.url ?? null,
    isUploading,
    error: pickerError ?? uploadError,
    /** True when the last upload failed for a reason that may go away (network, server); the same file is kept. */
    canRetry: !pickerError && failedFile !== null && !isUploading,
    retry,
    openPicker: picker.open,
    inputProps: picker.inputProps,
    displaySize: LOGO_DISPLAY_SIZE,
  };
}
