// Headless file picker (FE-U01 common element #3). Hides the native input,
// checks type and size before anything is uploaded, and exposes open().

import { useRef, useState, type ChangeEvent } from 'react';

export interface UseFilePickerOptions {
  /** Allowed MIME types, e.g. ['image/png']. */
  accept: readonly string[];
  maxBytes: number;
  /** Called once per accepted file, in the order they were picked. */
  onFile: (file: File) => void;
  /** Lets the user pick several files at once. A file that fails the checks is skipped and reported. */
  multiple?: boolean;
}

export function useFilePicker({ accept, maxBytes, onFile, multiple = false }: UseFilePickerOptions) {
  const inputRef = useRef<HTMLInputElement>(null);
  const [error, setError] = useState<string | null>(null);

  const problemWith = (file: File): string | null => {
    if (!accept.includes(file.type)) return 'Use a JPEG, PNG or WebP image.';
    if (file.size > maxBytes) return `The image must be ${Math.round(maxBytes / 1024 / 1024)} MB or smaller.`;
    return null;
  };

  const onChange = (e: ChangeEvent<HTMLInputElement>) => {
    const files = Array.from(e.target.files ?? []).slice(0, multiple ? undefined : 1);
    e.target.value = ''; // allow picking the same file again
    if (files.length === 0) return;
    let firstProblem: string | null = null;
    for (const file of files) {
      const problem = problemWith(file);
      if (problem) {
        firstProblem ??= files.length > 1 ? `${file.name}: ${problem}` : problem;
      } else {
        onFile(file);
      }
    }
    setError(firstProblem);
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
      multiple,
      onChange,
    },
  };
}
