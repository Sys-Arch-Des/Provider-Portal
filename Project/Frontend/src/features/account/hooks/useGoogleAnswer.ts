import { useEffect, useState } from 'react';
import { useLocation, useNavigate } from 'react-router';

/** What Account Service put behind the # when it sent the browser back: a one-time code or an error code. */
export interface GoogleAnswer {
  /** Tells two visits apart, also when they bring the same answer. */
  visit: string;
  code: string | null;
  error: string | null;
}

function readAnswer(hash: string, visit: string): GoogleAnswer | null {
  if (!hash) return null;
  const params = new URLSearchParams(hash.slice(1));
  return { visit, code: params.get('code'), error: params.get('error') };
}

/** Reads the answer once, then takes it out of the address bar and the history: the code is a secret. */
export function useGoogleAnswer(): GoogleAnswer | null {
  const { pathname, hash, key } = useLocation();
  const navigate = useNavigate();
  const [answer, setAnswer] = useState(() => readAnswer(hash, key));

  // Another answer arrived while this page was showing.
  if (hash && key !== answer?.visit) setAnswer(readAnswer(hash, key));

  useEffect(() => {
    if (hash) void navigate(pathname, { replace: true });
  }, [hash, navigate, pathname]);

  return answer;
}
