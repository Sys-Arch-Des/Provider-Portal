// Words and numbers for the Reviews page. Everything here only formats CP's figures; nothing is worked out again.
import { TOPICS, type PresetOption, type RatingSummary, type Topic } from '../types';

export const TOPIC_LABELS: Record<Topic, string> = {
  SERVICE: 'Service',
  FRIENDLINESS: 'Friendliness',
  ROOM: 'Room',
};

const number = (value: number) => value.toLocaleString('en-GB', { maximumFractionDigits: 2 });

/** CP's average as sent (at most two decimals), or a dash when a topic has no ratings yet. */
export function formatScore(average: number | null): string {
  return average === null ? '–' : number(average);
}

/** CP's percentage as sent: 64 -> "64%", 33.3 -> "33.3%". */
export function formatPercentage(percentage: number): string {
  return `${number(percentage)}%`;
}

export function reviewCountText(count: number): string {
  return `${number(count)} ${count === 1 ? 'review' : 'reviews'}`;
}

/** "4-5" -> "4–5 stars", "1" -> "1 star". */
export function starGroupText(starGroup: string): string {
  return `${starGroup.replace('-', '–')} ${starGroup === '1' ? 'star' : 'stars'}`;
}

/** Width of a score bar, as a share of 5 stars. */
export function barShare(average: number | null): number {
  if (average === null) return 0;
  return Math.min(100, Math.max(0, (average / 5) * 100));
}

export function reviewedOn(timestamp: string): string {
  const date = new Date(timestamp).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' });
  return `Reviewed ${date}`;
}

export interface PresetGroup {
  topic: Topic;
  starGroup: string;
  options: PresetOption[];
}

/** CP's preset answers, one group per topic and star group, in the order CP sent them. */
export function presetGroups(summary: RatingSummary): PresetGroup[] {
  const groups: PresetGroup[] = [];
  for (const topic of TOPICS) {
    for (const option of summary.subcategories[topic]?.presetOptions ?? []) {
      const group = groups.find((g) => g.topic === topic && g.starGroup === option.starGroup);
      if (group) group.options.push(option);
      else groups.push({ topic, starGroup: option.starGroup, options: [option] });
    }
  }
  return groups;
}
