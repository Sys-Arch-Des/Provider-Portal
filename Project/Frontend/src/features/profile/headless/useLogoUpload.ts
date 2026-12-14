// Headless business component: logo upload (PP-PROFILE-M01).
// Validates on the client, uploads, and reports the processed logo.
// The backend resizes/compresses to the team standard (256x256 WebP, design §5.2).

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

  const upload = useCallback(
    async (file: File) => {
      setIsUploading(true);
      setUploadError(null);
      try {
        const logo = await api.uploadLogo(file);
        onUploaded?.(logo);
      } catch (e) {
        setUploadError(toProfileApiError(e).message);
      } finally {
        setIsUploading(false);
      }
    },
    [api, onUploaded],
  );

  const picker = useFilePicker({ accept: LOGO_ACCEPT, maxBytes: LOGO_MAX_BYTES, onFile: upload });

  return {
    logoUrl: current?.url ?? null,
    isUploading,
    error: picker.error ?? uploadError,
    openPicker: picker.open,
    inputProps: picker.inputProps,
    displaySize: LOGO_DISPLAY_SIZE,
  };
}
