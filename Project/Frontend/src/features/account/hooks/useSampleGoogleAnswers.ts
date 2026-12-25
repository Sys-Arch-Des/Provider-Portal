import { useAccountService } from '../services/AccountServiceContext';

/** Answers to choose from in place of Google's page, or undefined with the real service. */
export function useSampleGoogleAnswers() {
  return useAccountService().sampleGoogleAnswers;
}
