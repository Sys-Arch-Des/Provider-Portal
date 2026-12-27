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

/** Heading of one star group's answers. A missing star group still shows its answers, under a plain heading. */
export function starGroupHeading(starGroup: string): string {
  return starGroup ? `Guests who gave ${starGroupText(starGroup)}` : 'All guests';
}

/** CP's count for one answer: "124 guests". */
export function guestCountText(count: number): string {
  return `${number(count)} ${count === 1 ? 'guest' : 'guests'}`;
}

/** Width of a score bar, as a share of 5 stars. */
export function barShare(average: number | null): number {
  if (average === null) return 0;
  const share = Math.min(100, Math.max(0, (average / 5) * 100));
  return Math.round(share * 100) / 100; // 4.4 -> 88, not 88.00000000000001
}

export function reviewedOn(timestamp: string): string {
  const date = new Date(timestamp).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' });
  return `Reviewed ${date}`;
}

export interface PresetGroup {
  /** CP's star group, or '' when CP sent none. */
  starGroup: string;
  options: PresetOption[];
  /**
   * Every answer has 0 guests. That only says nobody ticked these answers: guests may rate without ticking any
   * (SRS 2.7), and CP-02 does not say how many guests gave these stars.
   */
  noneTicked: boolean;
}

export interface TopicPresets {
  topic: Topic;
  groups: PresetGroup[];
}

/** CP's preset answers, one entry per topic, each with its star groups in the order CP sent them. */
export function presetTopics(summary: RatingSummary): TopicPresets[] {
  const topics: TopicPresets[] = [];
  for (const topic of TOPICS) {
    const groups: PresetGroup[] = [];
    for (const option of summary.subcategories[topic]?.presetOptions ?? []) {
      const starGroup = typeof option.starGroup === 'string' ? option.starGroup : '';
      const group = groups.find((g) => g.starGroup === starGroup);
      if (group) group.options.push(option);
      else groups.push({ starGroup, options: [option], noneTicked: false });
    }
    for (const group of groups) group.noneTicked = group.options.every((o) => o.count === 0);
    if (groups.length > 0) topics.push({ topic, groups });
  }
  return topics;
}
