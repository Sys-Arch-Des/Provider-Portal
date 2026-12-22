import type { ChangeEvent, ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ProfileApiProvider } from '../services/ProfileApiContext';
import { createMockProfileApi } from '../services/profileApi.mock';
import type { ProfileApi } from '../services/profileApi';
import type { LogoView, ProfileApiError } from '../types';
import { LOGO_MAX_BYTES, initialsOf, useLogoUpload } from './useLogoUpload';

const LOGO: LogoView = { url: 'blob:logo', width: 256, height: 256, sizeBytes: 1000 };

function renderUpload(overrides: Partial<ProfileApi> = {}) {
  const api: ProfileApi = { ...createMockProfileApi(0), uploadLogo: async () => LOGO, ...overrides };
  const onUploaded = vi.fn();
  const wrapper = ({ children }: { children: ReactNode }) => <ProfileApiProvider api={api}>{children}</ProfileApiProvider>;
  const { result } = renderHook(() => useLogoUpload({ current: null, onUploaded }), { wrapper });
  return { result, onUploaded };
}

/** Simulates picking a file in the hidden input. */
function pick(result: ReturnType<typeof renderUpload>['result'], file: File) {
  act(() => {
    result.current.inputProps.onChange({ target: { files: [file], value: '' } } as unknown as ChangeEvent<HTMLInputElement>);
  });
}

const png = (bytes = 1000) => new File([new Uint8Array(bytes)], 'logo.png', { type: 'image/png' });

describe('useLogoUpload', () => {
  it('uploads a valid image and reports the processed logo', async () => {
    const { result, onUploaded } = renderUpload();
    pick(result, png());
    await waitFor(() => expect(onUploaded).toHaveBeenCalledWith(LOGO));
    expect(result.current.error).toBeNull();
    expect(result.current.isUploading).toBe(false);
  });

  it('rejects a file of the wrong type in the browser, without uploading', () => {
    const uploadLogo = vi.fn();
    const { result } = renderUpload({ uploadLogo });
    pick(result, new File(['gif'], 'logo.gif', { type: 'image/gif' }));
    expect(result.current.error).toBe('Use a JPEG, PNG or WebP image.');
    expect(result.current.canRetry).toBe(false);
    expect(uploadLogo).not.toHaveBeenCalled();
  });

  it('rejects a file over 5 MB in the browser, without uploading', () => {
    const uploadLogo = vi.fn();
    const { result } = renderUpload({ uploadLogo });
    pick(result, png(LOGO_MAX_BYTES + 1));
    expect(result.current.error).toBe('The image must be 5 MB or smaller.');
    expect(uploadLogo).not.toHaveBeenCalled();
  });

  it('keeps the file after a network error, and "Try again" uploads it again', async () => {
    let fail = true;
    const uploadLogo = vi.fn(async (): Promise<LogoView> => {
      if (fail) throw new TypeError('Failed to fetch');
      return LOGO;
    });
    const { result, onUploaded } = renderUpload({ uploadLogo });
    const file = png();
    pick(result, file);
    await waitFor(() => expect(result.current.error).toBe('The upload failed: could not reach the server.'));
    expect(result.current.canRetry).toBe(true);

    fail = false;
    await act(async () => result.current.retry());
    await waitFor(() => expect(onUploaded).toHaveBeenCalledWith(LOGO));
    expect(uploadLogo).toHaveBeenLastCalledWith(file);
    expect(result.current.error).toBeNull();
    expect(result.current.canRetry).toBe(false);
  });

  it('shows a server rejection without offering a retry', async () => {
    const rejection: ProfileApiError = {
      status: 415,
      code: 'UNSUPPORTED_IMAGE_TYPE',
      message: 'Use a JPEG, PNG or WebP image.',
      retryable: false,
      fieldErrors: [],
    };
    const { result } = renderUpload({ uploadLogo: () => Promise.reject(rejection) });
    pick(result, png());
    await waitFor(() => expect(result.current.error).toBe('Use a JPEG, PNG or WebP image.'));
    expect(result.current.canRetry).toBe(false);
  });

  it('makes initials from the company name', () => {
    expect(initialsOf('Lotus Riverside Co., Ltd')).toBe('LR');
    expect(initialsOf('')).toBe('?');
  });
});
