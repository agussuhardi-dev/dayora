import { Focus, HabitTimerStatus, Task, TimeEntry } from '../../api';
import { ActivityItem, ActivityTimerContext } from '../activity/activity.api';

import { activityAppIconTarget, activityTargetDisplay } from '../activity/activity-target-icon.component';

export type TodayHistoryKind = 'Focus' | 'Activity' | 'Habit' | 'Manual time' | 'Tasks';
export interface TodayHistoryRow {
  id: string;
  kind: TodayHistoryKind;
  icon: string;
  image?: string;
  title: string;
  detail: string;
  at: number;
  seconds?: number;
}

export function todayRange(now = new Date()) {
  const start = new Date(now);
  start.setHours(0, 0, 0, 0);
  const end = new Date(start);
  end.setDate(end.getDate() + 1);
  return { from: start.toISOString(), to: end.toISOString() };
}

export function todayHistoryRows(
  range: ReturnType<typeof todayRange>, workspace: string, tasks: Task[], focus: Focus[],
  contexts: ActivityTimerContext[], habitStatus: HabitTimerStatus | null, activity: ActivityItem[], manual: TimeEntry[],
  appIcons: ReadonlyMap<string, string> = new Map(),
): TodayHistoryRow[] {
  const from = Date.parse(range.from), to = Date.parse(range.to);
  const duration = (start: number, end: number) => Math.floor(Math.max(0, Math.min(end, to) - Math.max(start, from)) / 1000);
  const within = (at: number) => at >= from && at < to;
  const taskNames = new Map(tasks.map(task => [task.id, task.title]));
  const rows: TodayHistoryRow[] = [];
  const focusSpans = new Map<string, ActivityTimerContext[]>();
  for (const span of contexts) {
    if (span.context !== 'FOCUS' || span.workspaceId !== workspace) continue;
    const spans = focusSpans.get(span.id) ?? [];
    spans.push(span);
    focusSpans.set(span.id, spans);
  }
  for (const session of focus) {
    const started = Date.parse(session.startedAt ?? '');
    const ended = Date.parse(session.endedAt ?? '');
    const at = within(ended) ? ended : Math.max(from, started);
    if (!(within(started) || within(ended) || focusSpans.has(session.id)) || !within(at)) continue;
    const label = session.phase === 'SHORT_BREAK' ? 'Short break' : session.phase === 'LONG_BREAK' ? 'Long break'
      : session.mode === 'POMODORO' ? 'Pomodoro' : 'Count Up';
    const state = session.state === 'COMPLETED' ? 'Completed' : session.state === 'CANCELLED' ? 'Cancelled'
      : session.state === 'PAUSED' ? 'Paused' : 'Running';
    const spans = focusSpans.get(session.id);
    const seconds = spans?.length && (started < from || session.state === 'RUNNING')
      ? spans.reduce((total, span) => total + duration(Date.parse(span.from), Date.parse(span.to)), 0)
      : session.state === 'RUNNING' ? undefined : session.activeDurationSeconds;
    rows.push({ id: 'focus:' + session.id, kind: 'Focus', icon: 'timer',
      title: taskNames.get(session.taskId ?? '') ?? label, detail: state, at, seconds });
    focusSpans.delete(session.id);
  }
  for (const [id, spans] of focusSpans) {
    const at = Math.max(...spans.map(span => Date.parse(span.from)));
    if (!within(at)) continue;
    rows.push({ id: 'focus:' + id, kind: 'Focus', icon: 'timer', title: 'Focus session',
      detail: 'Continued from earlier', at,
      seconds: spans.reduce((total, span) => total + duration(Date.parse(span.from), Date.parse(span.to)), 0) });
  }
  const habits = [habitStatus?.current, habitStatus?.latest];
  for (const span of contexts) {
    if (span.context !== 'HABIT' || habits.some(habit => habit?.id === span.id)) continue;
    const start = Date.parse(span.from), end = Date.parse(span.to);
    if (!within(start)) continue;
    rows.push({ id: 'habit:' + span.id, kind: 'Habit', icon: 'repeat', title: 'Habit session',
      detail: 'Timed activity', at: within(end) ? end : start, seconds: duration(start, end) });
  }
  for (const habit of habits) {
    if (!habit) continue;
    const start = Date.parse(habit.startedAt), end = habit.endedAt ? Date.parse(habit.endedAt) : habitStatus?.epochMillis ?? start;
    const at = habit.endedAt && within(end) ? end : Math.max(start, from);
    if (!within(at) || start >= to || end < from) continue;
    rows.push({ id: 'habit:' + habit.id, kind: 'Habit', icon: 'repeat', title: habit.name, at,
      detail: !habit.endedAt ? 'Running' : habit.source === 'ANDROID_SLEEP_ESTIMATE' ? 'Estimated sleep'
        : habit.counted ? 'Completed' : 'Session ended',
      seconds: duration(start, end) });
  }
  for (const item of activity) {
    const at = Math.max(from, Date.parse(item.startedAt));
    if (!within(at)) continue;
    const blocked = item.kind === 'BLOCKED', state = item.kind === 'STATE';
    const seconds = Math.floor(item.time.totalMillis / 1000);
    const key = activityAppIconTarget(item.targetType, item.target);
    const display = state ? undefined : activityTargetDisplay(item.targetType, item.target, item.application, key ? appIcons.get(key) : undefined);
    const appName = item.targetType === 'APP' ? item.appName : undefined;
    rows.push({ id: `activity:${item.deviceId}:${item.id}`, kind: 'Activity',
      icon: blocked ? 'block' : display?.icon ?? 'lock', image: display?.image,
      title: state ? (item.target === 'locked' ? 'Device locked' : item.target === 'idle' ? 'Device idle' : 'Tracking paused')
        : item.pageTitle || appName || display?.label || item.target,
      detail: blocked ? 'Blocked attempt' : state ? 'Device state'
        : item.targetType === 'ACTIVITY' ? 'Watch activity'
        : item.targetType === 'DOMAIN' ? (item.pageTitle ? item.target : 'Website use') : (item.pageTitle && appName) || 'App use',
      at, seconds: !blocked && !state ? seconds : undefined });
  }
  for (const entry of manual) {
    if (entry.source !== 'MANUAL') continue;
    const start = Date.parse(entry.startedAt), end = Date.parse(entry.endedAt);
    const at = within(end) ? end : Math.max(from, start);
    if (!within(at) || start >= to || end < from) continue;
    rows.push({ id: 'manual:' + entry.id, kind: 'Manual time', icon: 'edit_note',
      title: taskNames.get(entry.taskId ?? '') ?? 'Manual entry', detail: 'Time logged', at, seconds: duration(start, end) });
  }
  for (const task of tasks) {
    const at = Date.parse(task.completedAt ?? '');
    if (within(at)) rows.push({ id: 'task:' + task.id, kind: 'Tasks', icon: 'task_alt', title: task.title, detail: 'Completed', at });
  }
  return rows.sort((a, b) => b.at - a.at || a.id.localeCompare(b.id));
}
