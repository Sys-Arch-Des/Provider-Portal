import { useEffect, useState } from 'react';
import { useLocation, useNavigate } from 'react-router';
import { readActivationLink } from '../services/accountService';

/** Reads the link from the address once, then takes it out of the address bar and the history: its token is a secret. */
export function useActivationLink() {
  const { pathname, search } = useLocation();
  const navigate = useNavigate();
  const [read, setRead] = useState(() => ({ search, link: readActivationLink(new URLSearchParams(search)) }));

  // Another link was opened while this page was showing.
  if (search && search !== read.search) {
    setRead({ search, link: readActivationLink(new URLSearchParams(search)) });
  }

  useEffect(() => {
    if (search) void navigate(pathname, { replace: true });
  }, [navigate, pathname, search]);

  return read.link;
}
