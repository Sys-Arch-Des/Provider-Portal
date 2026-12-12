// Headless file picker (FE-U01 common element #3). Hides the native input,
// checks type and size before anything is uploaded, and exposes open().

import { useRef, useState } from 'react';

export function useFilePicker({ accept, maxBytes, onFile }) {
  const inputRef = useRef(null);
  const [error, setError] = useState(null);

  const onChange = (e) => {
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
      type: 'file',
      accept: accept.join(','),
      hidden: true,
      onChange,
    },
  };
}
