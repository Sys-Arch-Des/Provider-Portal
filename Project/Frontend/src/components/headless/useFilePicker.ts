// Headless file picker (FE-U01 common element #3). Hides the native input,
// checks type and size before anything is uploaded, and exposes open().

import { useRef, useState, type ChangeEvent } from 'react';

export interface UseFilePickerOptions {
  /** Allowed MIME types, e.g. ['image/png']. */
  accept: readonly string[];
  maxBytes: number;
  onFile: (file: File) => void;
}

export function useFilePicker({ accept, maxBytes, onFile }: UseFilePickerOptions) {
  const inputRef = useRef<HTMLInputElement>(null);
  const [error, setError] = useState<string | null>(null);

  const onChange = (e: ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = ''; // allow picking the same file again
    if (!file) return;
    if (!accept.includes(file.type)) {
      setError('Use a JPEG, PNG or WebP image.');
      return;
    }
    if (file.size > maxBytes) {
      setError(`The image must be ${Math.round(maxBytes / 1024 / 1024)} MB or smaller.`);
      return;
    }
    setError(null);
    onFile(file);
  };

  return {
    error,
    setError,
    open: () => inputRef.current?.click(),
    inputProps: {
      ref: inputRef,
      type: 'file' as const,
      accept: accept.join(','),
      hidden: true,
      onChange,
    },
  };
}
