import type { AnalyticsSummary } from '../api';

export const analyticsTimeCategories = [
  { id: 'usage', label: 'App & site usage', icon: 'devices', account: true },
  { id: 'focus', label: 'Focus', icon: 'timer', account: false },
  { id: 'break', label: 'Pomodoro breaks', icon: 'coffee', account: false },
  { id: 'habit', label: 'Habit time', icon: 'timelapse', account: true },
  { id: 'manual', label: 'Manual time', icon: 'schedule', account: false },
] as const;

export function analyticsTimeByCategory(summary: AnalyticsSummary | null, usageMillis = summary?.usageMillis ?? 0) {
  return {
    usage: usageMillis / 1000,
    focus: summary?.focusHistorySeconds ?? summary?.focusSeconds ?? 0,
    break: summary?.breakSeconds ?? 0,
    habit: summary?.habitHistorySeconds ?? summary?.habitSeconds ?? 0,
    manual: summary?.manualSeconds ?? 0,
  };
}

export type AnalyticsPeriod = 'day' | 'week' | 'month';

export function analyticsDateInZone(timezone: string, instant = new Date()): string {
  const date = new Intl.DateTimeFormat('en-CA', {
    timeZone: timezone, year: 'numeric', month: '2-digit', day: '2-digit',
  }).formatToParts(instant);
  const part = (type: 'year' | 'month' | 'day') => date.find(item => item.type === type)!.value;
  return `${part('year')}-${part('month')}-${part('day')}`;
}

export function shiftAnalyticsPeriod(start: string, period: AnalyticsPeriod, step: number): string {
  const date = new Date(`${start}T00:00:00Z`);
  if (period === 'month') date.setUTCMonth(date.getUTCMonth() + step, 1);
  else date.setUTCDate(date.getUTCDate() + (period === 'week' ? 7 : 1) * step);
  return date.toISOString().slice(0, 10);
}

export function analyticsPeriodRange(anchor: string, period: AnalyticsPeriod, today: string) {
  const date = new Date(`${anchor > today ? today : anchor}T00:00:00Z`);
  if (period === 'week') date.setUTCDate(date.getUTCDate() - (date.getUTCDay() + 6) % 7);
  if (period === 'month') date.setUTCDate(1);
  const from = date.toISOString().slice(0, 10);
  const next = shiftAnalyticsPeriod(from, period, 1);
  const lastDay = shiftAnalyticsPeriod(next, 'day', -1);
  return { from, to: lastDay > today ? today : lastDay, next };
}

export function formatAnalyticsDuration(totalSeconds: number): string {
  totalSeconds = Math.floor(totalSeconds);
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor(totalSeconds / 60) % 60;
  const seconds = totalSeconds % 60;
  const parts: string[] = [];
  if (hours) parts.push(`${hours}h`);
  if (minutes) parts.push(`${minutes}m`);
  if (seconds || !parts.length) parts.push(`${seconds}s`);
  return parts.join(' ');
}
